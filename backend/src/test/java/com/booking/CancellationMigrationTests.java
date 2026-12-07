package com.booking;

import static org.assertj.core.api.Assertions.*;
import java.sql.Connection;
import java.time.OffsetDateTime;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
class CancellationMigrationTests {
    @Autowired DataSource source;
    @Test void existingV8OrdersSurviveUpgradeAndUseOriginalCancellationDate() throws Exception {
        String schema="policy_upgrade_"+UUID.randomUUID().toString().replace("-","");
        try(Connection connection=source.getConnection()) {
            assertThat(connection.getCatalog()).endsWith("_test");
            String original=connection.getSchema();
            try {
                Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).target("8").load().migrate();
                connection.setSchema(schema);
                var jdbc=new JdbcTemplate(new SingleConnectionDataSource(connection,true));
                UUID user=UUID.randomUUID();
                jdbc.update("INSERT INTO users(id,email,password_hash,name,phone) VALUES (?,?,?,?,?)",user,"migration@example.test","not-a-login","升版測試","0912345678");
                UUID full=order(jdbc,user,"FULL","PAID","2026-12-05T23:59:59+08:00");
                UUID half=order(jdbc,user,"HALF","PAID","2026-12-06T00:00:00+08:00");
                UUID unpaid=order(jdbc,user,"UNPAID","UNPAID","2026-12-05T12:00:00+08:00");
                UUID sameDay=order(jdbc,user,"TODAY","PAID","2026-12-10T09:00:00+08:00");
                Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema).load().migrate();
                assertThat(jdbc.queryForObject("SELECT suggested_refund_amount FROM booking_orders WHERE id=?",Long.class,full)).isEqualTo(501);
                assertThat(jdbc.queryForObject("SELECT suggested_refund_amount FROM booking_orders WHERE id=?",Long.class,half)).isEqualTo(250);
                assertThat(jdbc.queryForObject("SELECT suggested_refund_amount FROM booking_orders WHERE id=?",Long.class,unpaid)).isZero();
                assertThat(jdbc.queryForObject("SELECT suggested_refund_amount FROM booking_orders WHERE id=?",Long.class,sameDay)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_orders WHERE special_cancel_status='NONE'",Long.class)).isEqualTo(4);
                assertThat(jdbc.queryForObject("SELECT refund_status FROM booking_orders WHERE id=?",String.class,half)).isEqualTo("PENDING_REVIEW");
            } finally {
                connection.setSchema(original);
                // Only this test's generated schema is removed, never public or development data.
                new JdbcTemplate(new SingleConnectionDataSource(connection,true)).execute("DROP SCHEMA IF EXISTS "+schema+" CASCADE");
            }
        }
    }
    private UUID order(JdbcTemplate jdbc,UUID user,String number,String payment,String cancelled) {
        UUID id=UUID.randomUUID();
        jdbc.update("""
                INSERT INTO booking_orders(id,order_number,member_id,created_by,source,status,payment_status,
                payment_method,customer_name,customer_phone,total_amount,pricing_version,cancelled_at,refund_status)
                VALUES (?,?,?,?,'MEMBER','CANCELLED',?,'CREDIT_CARD','測試','0912345678',501,
                (SELECT MAX(version) FROM pricing_versions),?,?)
                """,id,number,user,user,payment,OffsetDateTime.parse(cancelled),payment.equals("PAID")?"PENDING_REVIEW":"NOT_REQUIRED");
        var at=OffsetDateTime.parse("2026-12-10T10:00:00+08:00");
        jdbc.update("INSERT INTO booking_items VALUES (?,?,?,?,?,?)",UUID.randomUUID(),id,
                UUID.fromString("00000000-0000-0000-0000-000000000001"),at,at.plusHours(1),501);
        return id;
    }
}
