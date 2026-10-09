package com.lftall;

import org.springframework.boot.SpringApplication;

public class TestLftallApiApplication {

	public static void main(String[] args) {
		SpringApplication.from(LftallApiApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
