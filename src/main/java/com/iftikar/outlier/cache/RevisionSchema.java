package com.iftikar.outlier.cache;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Configuration
public class RevisionSchema {
    @Bean
    @DependsOn("chatSchema")
    InitializingBean responseRevisions(JdbcTemplate db, TransactionTemplate transactions) throws IOException {
        // Send the script intact so Spring does not split PL/pgSQL function bodies on semicolons.
        String script = new ClassPathResource("revisions.sql").getContentAsString(StandardCharsets.UTF_8);
        return () -> transactions.executeWithoutResult(status -> db.execute(script));
    }
}
