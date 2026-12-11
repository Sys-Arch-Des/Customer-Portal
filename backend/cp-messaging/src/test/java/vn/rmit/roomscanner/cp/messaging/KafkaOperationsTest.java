package vn.rmit.roomscanner.cp.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

class KafkaOperationsTest {

    @Test
    void everyRequestHasASendTopicAndADifferentReplyTopic() {
        assertThat(KafkaOperations.REQUEST_REPLY).hasSize(14);
        for (KafkaOperation operation : KafkaOperations.REQUEST_REPLY) {
            assertThat(operation.requestTopic()).as(operation.id()).startsWith("rs.");
            assertThat(operation.replyTopic()).as(operation.id()).startsWith("rs.")
                    .isNotEqualTo(operation.requestTopic());
            assertThat(operation.requestType()).as(operation.id()).endsWith(".request");
        }
    }

    @Test
    void operationIdsAndRequestTypesAreUnique() {
        Set<String> ids = new HashSet<>();
        Set<String> requestTypes = new HashSet<>();
        for (KafkaOperation operation : KafkaOperations.REQUEST_REPLY) {
            assertThat(ids.add(operation.id())).as(operation.id()).isTrue();
            assertThat(requestTypes.add(operation.requestType())).as(operation.requestType()).isTrue();
        }
    }

    @Test
    void matchesTheContractIndex() {
        assertThat(KafkaOperations.PP_04_CREATE_BOOKING).isEqualTo(new KafkaOperation("PP-04",
                "rs.pp.booking.request", "booking.create.request", "rs.pp.booking.response", "booking.create.response"));
        assertThat(KafkaOperations.PP_09_PAYMENT_OPERATION.replyTopic()).isEqualTo("rs.pp.payment.command.response");
        assertThat(KafkaOperations.CP_05_PAYMENT_OPERATION_RESULT.topic()).isEqualTo("rs.pp.payment.command.result");
    }

    @Test
    void refusesAnOperationWithoutAReplyTopic() {
        assertThatThrownBy(() -> new KafkaOperation("X-01", "rs.x.request", "x.request", " ", "x.response"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KafkaOperation("X-01", "rs.x", "x.request", "rs.x", "x.response"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
