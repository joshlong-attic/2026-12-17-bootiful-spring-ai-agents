package com.example.adoptions_ftw;

import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.FileCheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.annotation.Id;
import org.springframework.data.repository.ListCrudRepository;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.File;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

@SpringBootApplication
public class AdoptionsFtwApplication {

    public static void main(String[] args) {
        SpringApplication.run(AdoptionsFtwApplication.class, args);
    }

}

interface DogRepository extends ListCrudRepository<Dog, Integer> {
}

record Dog(@Id int id, String name, String description) {
}


@Controller
@ResponseBody
class AgentController {

    private final GraphAgent<String, ScheduledAdoption> agent;

    AgentController(Graph<String, ScheduledAdoption> agent) {
        this.agent = GraphAgent
                .builder(agent)
                .enable(new CheckpointFeature(new FileCheckpointStore(new File("checkpoint"))))
                .build();
    }

    @GetMapping("/adoptions/{id}/answer")
    Map<String, Object> answer(@RequestParam String answer, @PathVariable String id) {
        var runId = new RunIdentification(id, id);
        try {
            var result = agent.resumeResult(runId, answer).output();
            return Map.of("id", id, "result", result);
        }//
        catch (InteractionRequiredException ire) {
            return Map.of("id", id, "question", ire.getPayload());
        }
    }

    @GetMapping("/adoptions")
    Map<String, Object> adopt(@RequestParam String application) {
        var id = UUID.randomUUID().toString();
        var runId = new RunIdentification(id, id);
        try {
            var result = agent.result(application, runId).output();
            return Map.of("id", id, "result", result);
        }//
        catch (InteractionRequiredException ire) {
            return Map.of("id", id, "question", ire.getPayload());
        }

    }

//
//    GraphAgent<String, ScheduledAdoption> adoptionGraphAgent() {
//        return GraphAgent
//                .builder(graph(null, null, null))
//                .build();
//    }
//

}

@Configuration
class AgentConfiguration {

    @Bean
    Graph<String, ScheduledAdoption> graph(
            DogRepository repository,
            IdentifyConfiguration identifyConfiguration,
            ScheduleConfiguration scheduleConfiguration) {

        var identifyNode = AgentNodes.subAgent("identify",
                identifyConfiguration.identifyChatClientAgent());
        var scheduleNode = AgentNodes.subAgent("schedule",
                scheduleConfiguration.scheduleChatClientAgent());
        var refineNode = AgentNodes.interrupt("refine",
                DogAdoptionSuggestion.class, String.class, DogAdoptionSuggestion::reply);

        var found = new Predicate<DogAdoptionSuggestion>() {
            @Override
            public boolean test(DogAdoptionSuggestion dogAdoptionSuggestion) {
                return dogAdoptionSuggestion.dogId() != null &&
                        repository.existsById(dogAdoptionSuggestion.dogId());
            }
        };

        return Graph
                .builder()
                .inputType(String.class)
                .outputType(ScheduledAdoption.class)
                .build(g -> {
                    g
                            .edge(g.start, identifyNode)
                            .conditionalEdge(identifyNode, refineNode, found.negate())
                            .edge(refineNode, identifyNode)
                            .edge(identifyNode, scheduleNode, found,
                                    das -> "schedule an appointment to pick up dog ID #" + das.dogId())
                            .edge(scheduleNode, g.end);

                });

    }

}


// start -> identify (-> refine -> identify) -> schedule -> end

record DogAdoptionSuggestion(Integer dogId, String reply) {
}

record ScheduledAdoption(int dogId, Instant schedule) {
}

@Configuration
class IdentifyConfiguration {

    @Bean
    ChatClientAgent<String, DogAdoptionSuggestion> identifyChatClientAgent() {
        return ChatClientAgent
                .builder(this.identifyChatClient(null, null, null))
                .outputType(DogAdoptionSuggestion.class)
                .build();
    }

    @Bean
    ToolCallback skillTool() {
        return org.springaicommunity.agent.tools.SkillsTool.builder()
                .addSkillsResource(new ClassPathResource("/META-INF/skills"))
                .build();
    }

    @Bean
    QuestionAnswerAdvisor questionAnswerAdvisor(VectorStore vectorStore) {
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
    ChatClient identifyChatClient(ToolCallback skillTool, QuestionAnswerAdvisor qa, ChatClient.Builder builder) {
        return builder
                .defaultTools(skillTool)
                .defaultAdvisors(qa)
                .defaultSystem("""
                        you're an assistant to help people find a dog to adopt at the Pooch Palace shelter.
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

@Configuration
class ScheduleConfiguration {

    @Bean
    ChatClientAgent<String, ScheduledAdoption> scheduleChatClientAgent() {
        return ChatClientAgent
                .builder(scheduleChatClient(null, null))
                .outputType(ScheduledAdoption.class)
                .build();
    }

    @Bean
    ChatClient scheduleChatClient(Scheduler scheduler, ChatClient.Builder builder) {
        return builder
                .defaultTools(scheduler)
                .build();
    }

}

@Service
class Scheduler {

    @Tool(description = "schedule an appointment to pick up or adopt a dog from a Pooch Palace location")
    Instant schedule(int dogId) {
        var i = Instant.now().plus(3, ChronoUnit.DAYS);
        IO.println("scheduling " + i + " for " + dogId);
        return i;
    }
}