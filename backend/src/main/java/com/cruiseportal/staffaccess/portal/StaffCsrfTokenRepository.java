package com.cruiseportal.staffaccess.portal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.session.Session;
import org.springframework.stereotype.Component;

/** Storage adapter for explicit JDBC sessions; Spring Security validates the token. */
@Component
class StaffCsrfTokenRepository implements CsrfTokenRepository {
    static final String COOKIE = StaffCsrfTokenRepository.class.getName() + ".cookie";
    static final String SESSION = StaffCsrfTokenRepository.class.getName() + ".session";
    static final String SESSION_LOADED = StaffCsrfTokenRepository.class.getName() + ".sessionLoaded";

    private final StaffSessions sessions;

    StaffCsrfTokenRepository(StaffSessions sessions) {
        this.sessions = sessions;
    }

    static String cookie(HttpServletRequest request) {
        if (request.getCookies() != null) {
            for (var cookie : request.getCookies()) {
                if (cookie.getName().equals("STAFF_SESSION")) {
                    return cookie.getValue();
                }
            }
        }
        return null;
    }

    @Override
    public CsrfToken generateToken(HttpServletRequest request) {
        return new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", StaffSessions.token());
    }

    @Override
    public CsrfToken loadToken(HttpServletRequest request) {
        Session session = Boolean.TRUE.equals(request.getAttribute(SESSION_LOADED))
                ? (Session) request.getAttribute(SESSION)
                : sessions.lockSession(cookie(request));
        if (session == null) {
            return null;
        }
        request.setAttribute(COOKIE, session.getId());
        String token = session.getAttribute("csrfToken");
        return token == null ? null : new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", token);
    }

    @Override
    public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
        // Invalid POST requests must not allocate anonymous sessions or issue cookies.
        if (request.getMethod().equals("GET") && request.getRequestURI().equals("/api/v1/staff/auth/csrf")) {
            Session existing = Boolean.TRUE.equals(request.getAttribute(SESSION_LOADED))
                    ? (Session) request.getAttribute(SESSION)
                    : sessions.lockSession(cookie(request));
            var session = sessions.saveCsrf(existing, token == null ? null : token.getToken());
            request.setAttribute(COOKIE, session.getId());
        }
    }
}
