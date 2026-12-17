package com.example.adoptions;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class AdoptionsApplicationTests {

    @Test
    void schedule(@Autowired ScheduleConfiguration scheduleConfiguration) {
        var chatClient = scheduleConfiguration.scheduleChatClient(null, null);
        this.out(chatClient, "fantastic. when can i pick up Prancer (dog ID #45)?");
    }

    @Test
    void identify(@Autowired IdentifyConfiguration identifyConfiguration) {
        var chatClient = identifyConfiguration.identifyChatClient(null, null, null);
        this.out(chatClient, "tell me some fun facts about cats");
        this.out(chatClient, "do u have any neurotic dogs?");
    }

    private void out(ChatClient cc, String prompt) {
        var o = cc.prompt(prompt).call().content();
        IO.println(o);
    }

}
