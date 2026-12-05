package com.adcausalrisk.backend.notification;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.adcausalrisk.backend.security.AppUserPrincipal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

/** Persisted in-app notifications for role hand-offs and operational reminders. */
@Service
public class NotificationService {

    public record NotificationView(long id, String title, String detail, String target,
                                   Instant createdAt, Instant readAt) {}

    public record NotificationPage(long unread, List<NotificationView> items) {}

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public NotificationService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public NotificationPage list(AppUserPrincipal user, int limit) {
        int size = Math.min(Math.max(limit, 1), 50);
        List<NotificationView> items = jdbc.query("""
                SELECT id,title,detail,target,created_at,read_at
                FROM notification WHERE recipient_user_id=?
                ORDER BY created_at DESC,id DESC LIMIT ?
                """, this::map, user.userId(), size);
        return new NotificationPage(unreadCount(user), items);
    }

    public long unreadCount(AppUserPrincipal user) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification WHERE recipient_user_id=? AND read_at IS NULL",
                Long.class, user.userId());
        return count == null ? 0 : count;
    }

    @Transactional
    public void markRead(AppUserPrincipal user, long id) {
        int updated = jdbc.update(
                "UPDATE notification SET read_at=? WHERE id=? AND recipient_user_id=? AND read_at IS NULL",
                Timestamp.from(clock.instant()), id, user.userId());
        if (updated == 0) {
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM notification WHERE id=? AND recipient_user_id=?",
                    Integer.class, id, user.userId());
            if (exists == null || exists == 0) {
                throw new BusinessException(ErrorCode.NOT_FOUND, "消息不存在");
            }
        }
    }

    @Transactional
    public int markAllRead(AppUserPrincipal user) {
        return jdbc.update(
                "UPDATE notification SET read_at=? WHERE recipient_user_id=? AND read_at IS NULL",
                Timestamp.from(clock.instant()), user.userId());
    }

    /** Writes one notification per active user holding the role. Returns the number of rows. */
    @Transactional
    public int createForRole(String role, String title, String detail, String target, Instant createdAt) {
        if (role == null || role.isBlank()) return 0;
        List<Long> recipients = jdbc.queryForList("""
                SELECT u.id FROM sys_user u
                JOIN user_role ur ON ur.user_id=u.id
                JOIN sys_role r ON r.id=ur.role_id
                WHERE r.role_code=? AND u.status='ACTIVE' ORDER BY u.id
                """, Long.class, role);
        if (recipients.isEmpty()) return 0;
        Instant occurred = createdAt == null ? clock.instant() : createdAt;
        for (Long userId : recipients) {
            jdbc.update("""
                    INSERT INTO notification(recipient_user_id,role_code,title,detail,target,created_at)
                    VALUES(?,?,?,?,?,?)
                    """, userId, role, title, detail, target, Timestamp.from(occurred));
        }
        return recipients.size();
    }

    private NotificationView map(ResultSet rs, int index) throws SQLException {
        Timestamp readAt = rs.getTimestamp("read_at");
        return new NotificationView(
                rs.getLong("id"),
                rs.getString("title"),
                rs.getString("detail"),
                rs.getString("target"),
                rs.getTimestamp("created_at").toInstant(),
                readAt == null ? null : readAt.toInstant());
    }
}
