package vn.rmit.roomscanner.cp.identity.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

public record AccountShard(short shardId, String shardName, JdbcClient jdbc, TransactionTemplate transaction) {}
