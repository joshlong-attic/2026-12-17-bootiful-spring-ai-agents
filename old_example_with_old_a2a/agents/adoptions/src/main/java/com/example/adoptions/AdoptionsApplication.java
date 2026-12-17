package com.example.adoptions;

import org.a2aproject.sdk.spec.*;
import org.springaicommunity.agent.tools.SkillsTool;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.a2a.server.AgentExecutorAdapter;
import org.springframework.ai.agent.a2a.server.ConvertingAgent;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.annotation.Id;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.File;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

@SpringBootApplication
public class AdoptionsApplication {

    public static void main(String[] args) {
        SpringApplication.run(AdoptionsApplication.class, args);
    }
}


record Dog(@Id int id, String name, String description) {
}

interface DogRepository extends ListCrudRepository<Dog, Integer> {
}

record ScheduledAdoption(int dogId, Instant when) {
}

record DogAdoptionSuggestion(Integer dogId, String reply) {
}


@Configuration
class A2aConfiguration {


    // AgentExecutor
    // Agent<List<Part>,List<Artifact>>
    // AgentCard

    @Bean
    AgentCard agentCard() {
        var url = "http://localhost:8080";
        var name = "Pooch Palace";
        var description = "Adopt a dog or your money back!";
        var v = "0.0.1";
        var id = "adoptions";
        return AgentCard
                .builder()
                .name(name)
                .version(v)
                .description(description)
                .defaultInputModes(List.of(MediaType.TEXT_PLAIN_VALUE))
                .defaultOutputModes(List.of(MediaType.APPLICATION_JSON_VALUE))
                .supportedInterfaces(List.of(new AgentInterface("JSONRPC", url)))
                .capabilities(AgentCapabilities.builder()
                        .streaming(false)
                        .pushNotifications(false)
                        .build())
                .skills(List.of(AgentSkill.builder()
                        .id(id)
                        .tags(List.of("adoptions", "dogs", "cats"))
                        .description(description)
                        .name(name)
                        .build())
                )
                .url(url)
                .build();
    }

    @Bean
    Agent<List<Part<?>>, List<Artifact>> a2aAgent(Graph<String, ScheduledAdoption> adoptionGraph) {
        var ga = GraphAgent.builder(adoptionGraph)
                .build();
        return ConvertingAgent
                .builder(ga)
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("${HOME}/Desktop/checkpoint-pt-deux"))))
                .build();
    }

    @Bean
    AgentExecutorAdapter agentExecutorAdapter() {
        return new AgentExecutorAdapter(a2aAgent(null));
    }

}


@Controller
@ResponseBody
class AgentController {

    private final GraphAgent<String, ScheduledAdoption> graphAgent;

    AgentController(
            @Value("file://${HOME}/Desktop/checkpoint") File checkpointFile,
            Graph<String, ScheduledAdoption> graphAgent) {
        this.graphAgent = GraphAgent
                .builder(graphAgent)
                .enable(new CheckpointFeature(new FileCheckpointStore(checkpointFile)))
                .build();
    }

    @GetMapping("/adoptions/{id}/answer")
    Map<String, Object> resume(@RequestParam String answer,
                               @PathVariable String id) throws Exception {
        var runId = new RunIdentification(id, id);
        try {
            var run = this.graphAgent.resumeResult(runId, answer);
            return Map.of("id", id, "application", run.output());
        } //
        catch (InteractionRequiredException ire) {
            return Map.of("id", id, "question", ire.getPayload());
        }
    }

    @GetMapping("/adoptions")
    Map<String, Object> adopt(@RequestParam String application) throws Exception {
        var id = UUID.randomUUID().toString();
        var runId = new RunIdentification(id, id);
        try {
            var run = this.graphAgent.result(application, runId);
            return Map.of("id", id, "application", run.output());
        } //
        catch (InteractionRequiredException ire) {
            return Map.of("id", id, "question", ire.getPayload());
        }

        /*try (var src = run.events()) {
            while (src.receiveNext()) {
                var next = src.next();
                IO.println(next);
                var messageToDisplayAsStreaming = switch (next) {
                    case ToolEvent.ToolCallCompletedEvent tc -> "...";
                    case AgentLifecycleEvent.AgentCompletedEvent agentCompletedEvent -> "...";
                    default -> "...";
                } ;
            }
        }
*/


    }

}

@Configuration
class AgentConfiguration {

    //@Bean

    @Bean
    Graph<String, ScheduledAdoption> graph(
            DogRepository repository,
            IdentifyConfiguration identifyConfiguration,
            ScheduleConfiguration scheduleConfiguration) {

        var identifyAgentNode = AgentNodes.subAgent("identify", identifyConfiguration.identifyChatClientAgent());

        var refineAgentNode = AgentNodes.interrupt("refine", DogAdoptionSuggestion.class,
                String.class, DogAdoptionSuggestion::reply);

        var scheduledAgentNode = AgentNodes.subAgent("schedule", scheduleConfiguration.scheduleChatClientAgent());

        var found = (Predicate<DogAdoptionSuggestion>) suggestion ->
                suggestion.dogId() != null && repository.existsById(suggestion.dogId());

        return Graph
                .builder()
                .inputType(String.class)
                .outputType(ScheduledAdoption.class)
                .build(g -> g
                        .edge(g.start, identifyAgentNode)
                        .conditionalEdge(identifyAgentNode, refineAgentNode, found.negate())
                        .edge(refineAgentNode, identifyAgentNode)
                        .edge(identifyAgentNode, scheduledAgentNode, found,
                                das ->
                                        "schedule an appointment to pick up dog ID #" + das.dogId())
                        .edge(scheduledAgentNode, g.end)
                );

    }
}

@Configuration
class IdentifyConfiguration {

    @Bean
    QuestionAnswerAdvisor questionAnswerAdvisor(
            DogRepository repository,
            VectorStore vectorStore) {

        if (false)
            repository.findAll().forEach(dog -> {
                var dogument = new Document("id: %s, name: %s, description: %s".formatted(
                        dog.id(), dog.name(), dog.description()
                ));
                vectorStore.add(List.of(dogument));
            });

        return QuestionAnswerAdvisor
                .builder(vectorStore)
                .promptTemplate(new PromptTemplate("""
                        
                        {query}
                        
                        Context information is below, surrounded by ---------------------
                        
                        if there's no information, then consider skills or information in the prompt to answer it.
                        
                        ---------------------
                        {question_answer_context}
                        ---------------------
                        
                        """))
                .build();
    }

    @Bean
    ToolCallback skillTool() {
        return SkillsTool //
                .builder()//
                .addSkillsResource(new ClassPathResource("/META-INF/skills")) //
                .build(); //
    }

    @Bean
    ChatClientAgent<String, DogAdoptionSuggestion> identifyChatClientAgent() {
        var chatClient = identifyChatClient(null, null, null);
        return ChatClientAgent
                .builder(chatClient)
                .outputType(DogAdoptionSuggestion.class)
                .build();
    }

    @Bean
    ChatClient identifyChatClient(QuestionAnswerAdvisor qa, ChatClient.Builder builder, ToolCallback skillTool) {
        return builder
                .defaultTools(skillTool)
                .defaultAdvisors(qa)
                .defaultSystem("""
                                you're an assistant to help people find a dog to adopt at the Pooch Palace shelter with locations
                                in san francisco, tokyo, taipei, shanghai, new york, london, auckland, singapore, paris, melbourne, brisbane, perth, and sydney.
                                the dogs available for adoption are in the context information. never invent dogs.
                                for general questions about pets, breeds, or why to adopt a cat or a dog,
                                always call the Skill tool to load the relevant skills first, and answer from what
                                they say, not from your general knowledge.
                                if exactly one dog in the context information matches what the person is looking for,
                                set id to that dog's id exactly as it appears in the context information, and in reply introduce the dog.
                                otherwise leave id null, and in reply describe the closest matching dogs (if any)
                                and ask a question that helps narrow it down to one.
                        """)
                .build();
    }

}

// start -> identify (-> refine -> identify) -> schedule -> end
@Service
class Scheduler {

    @Tool(description = "schedule an appointment to pickup or adopt a dog from a Pooch Palace location")
    Instant schedule(@ToolParam int dogId) {
        var i = Instant.now().plus(3, ChronoUnit.DAYS);
        IO.println("scheduling " + dogId + " for " + i);
        return i;
    }
}

@Configuration
class ScheduleConfiguration {

    @Bean
    ChatClient scheduleChatClient(
            Scheduler scheduler,
            ChatClient.Builder builder) {
        return builder.defaultTools(scheduler).build();
    }

    @Bean
    ChatClientAgent<String, ScheduledAdoption> scheduleChatClientAgent() {
        return ChatClientAgent
                .builder(this.scheduleChatClient(null, null))
                .outputType(ScheduledAdoption.class)
                .build();
    }
}

