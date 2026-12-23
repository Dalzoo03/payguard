package com.payguard;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@org.springframework.test.context.ContextConfiguration(initializers = com.payguard.support.ContainerDatabase.class)
@SpringBootTest
class PayguardApplicationTests {

	@Test
	void contextLoads() {
	}

}
