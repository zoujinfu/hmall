package com.hmall.pay;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.cloud.openfeign.EnableFeignClients;
import com.hmall.api.config.DefaultFeignConfig;

@SpringBootApplication
@MapperScan("com.hmall.pay.mapper")
@EnableFeignClients(clients = {com.hmall.api.client.UserClient.class, com.hmall.api.client.TradeClient.class}, defaultConfiguration = DefaultFeignConfig.class)
public class PayApplication {
    public static void main(String[] args) {
        SpringApplication.run(PayApplication.class, args);
    }
}
