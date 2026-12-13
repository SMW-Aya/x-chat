package com.xchat;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootApplication
@RestController
public class XChatApplication {

    public static void main(String[] args) {
        SpringApplication.run(XChatApplication.class, args);
    }

    @GetMapping("/")
    public String home() {
        return "X-chat 已启动";
    }
}
