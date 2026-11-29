package com.parity;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class ParityApplication {

	public static void main(String[] args) {
		SpringApplication.run(ParityApplication.class, args);
	}

}
