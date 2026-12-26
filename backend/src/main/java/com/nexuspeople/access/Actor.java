package com.nexuspeople.access;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Quem está agindo. Recarregado a cada requisição, então mudanças de acesso valem imediatamente. */
public record Actor(UUID userId, String email, String name, boolean platformAdmin, UUID tenantId, String roleName,
                    Set<Permission> permissions, List<UUID> departmentIds, List<UUID> unitIds) {

    static final String ROUTINE = "ROUTINE";

    /** Verdadeiro quando uma automação ou conector age em nome da pessoa. */
    public static boolean isRoutine() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && ROUTINE.equals(auth.getDetails());
    }

    public static Optional<Actor> current() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof Actor a ? Optional.of(a) : Optional.empty();
    }

    public static Actor require() { return current().orElseThrow(); }

    public boolean can(Permission permission) { return permissions.contains(permission); }

    List<GrantedAuthority> authorities() {
        var result = new ArrayList<GrantedAuthority>();
        permissions.forEach(p -> result.add(new SimpleGrantedAuthority(p.name())));
        if (tenantId != null) result.add(new SimpleGrantedAuthority("MEMBER"));
        if (platformAdmin) result.add(new SimpleGrantedAuthority("PLATFORM_ADMIN"));
        return result;
    }
}
