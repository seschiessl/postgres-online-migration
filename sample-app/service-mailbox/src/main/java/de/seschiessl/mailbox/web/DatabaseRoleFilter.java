package de.seschiessl.mailbox.web;

import de.seschiessl.mailbox.config.MailboxProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Puts the role of the database of this instance into the header {@code X-Database} of every answer, also of
 * the failed ones. The load generator records it per request: that is how the measurements show from which
 * database a request was served.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DatabaseRoleFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Database";

    private final String role;

    public DatabaseRoleFilter(MailboxProperties properties) {
        this.role = properties.databaseRole();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader(HEADER, role);
        chain.doFilter(request, response);
    }
}
