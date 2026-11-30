package com.endpoint.frelog.domain.auth.session;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;

import static org.springframework.test.web.client.ExpectedCount.never;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class BrokerRevocationsTest {
    private static final URI ENDPOINT = URI.create("https://wall.example:8444/internal/broker/disconnect");

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    void namesOneLoginSessionOrEveryOtherSessionOfTheUser() {
        var builder = RestClient.builder();
        var mock = MockRestServiceServer.bindTo(builder).build();
        var revocations = new BrokerRevocations(builder.build(), ENDPOINT, "internal-token");
        mock.expect(requestTo(ENDPOINT)).andExpect(header("X-Agora-Internal-Token", "internal-token"))
                .andExpect(content().json("{\"session_id\":\"session-1\"}", org.springframework.test.json.JsonCompareMode.STRICT)).andRespond(withStatus(HttpStatus.ACCEPTED));
        mock.expect(requestTo(ENDPOINT))
                .andExpect(content().json("{\"user_id\":7,\"keep_session_id\":\"session-2\"}", org.springframework.test.json.JsonCompareMode.STRICT)).andRespond(withStatus(HttpStatus.ACCEPTED));
        mock.expect(requestTo(ENDPOINT))
                .andExpect(content().json("{\"user_id\":8}", org.springframework.test.json.JsonCompareMode.STRICT)).andRespond(withStatus(HttpStatus.ACCEPTED));
        revocations.session("session-1");
        revocations.userExcept(7L, "session-2");
        revocations.user(8L);
        mock.verify(Duration.ofSeconds(3));
    }

    @Test
    void waitsForTheRevokingTransactionToCommit() {
        var builder = RestClient.builder();
        var mock = MockRestServiceServer.bindTo(builder).build();
        var revocations = new BrokerRevocations(builder.build(), ENDPOINT, "internal-token");
        TransactionSynchronizationManager.initSynchronization();
        revocations.session("session-1");
        mock.verify(); // Nothing sent yet: a rolled-back logout must not disconnect anyone.

        mock.expect(requestTo(ENDPOINT)).andRespond(withStatus(HttpStatus.ACCEPTED));
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        mock.verify(Duration.ofSeconds(3));
    }

    @Test
    void brokerFailuresNeverEscapeAndNothingIsSentWithoutAToken() {
        var builder = RestClient.builder();
        var mock = MockRestServiceServer.bindTo(builder).build();
        mock.expect(requestTo(ENDPOINT)).andRespond(withServerError());
        new BrokerRevocations(builder.build(), ENDPOINT, "internal-token").post(java.util.Map.of("user_id", 7));
        mock.verify();

        var silentBuilder = RestClient.builder();
        var silent = MockRestServiceServer.bindTo(silentBuilder).build();
        silent.expect(never(), requestTo(ENDPOINT));
        new BrokerRevocations(silentBuilder.build(), ENDPOINT, "").post(java.util.Map.of("user_id", 7));
        silent.verify();
    }
}
