package com.nexuspeople.connectors;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/sources/{source}/connector")
public class ConnectorController {
    record Body(@NotNull @Valid ConnectorConfig config, String secret, Integer everyHours, int runHour) {}
    record Found(ConnectorService.View connector) {}

    private final ConnectorService connectors;

    ConnectorController(ConnectorService connectors) { this.connectors = connectors; }

    @GetMapping
    @PreAuthorize("hasAuthority('SOURCES_MANAGE')")
    public Found get(@PathVariable UUID source) { return new Found(connectors.view(source)); }

    @PutMapping
    @PreAuthorize("hasAuthority('SOURCES_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void save(@PathVariable UUID source, @Valid @RequestBody Body b) {
        connectors.save(source, new ConnectorService.Input(b.config(), b.secret(), b.everyHours(), b.runHour()));
    }

    @DeleteMapping
    @PreAuthorize("hasAuthority('SOURCES_MANAGE')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID source) { connectors.remove(source); }

    @PostMapping("/test")
    @PreAuthorize("hasAuthority('SOURCES_MANAGE')")
    public ConnectorService.Tested test(@PathVariable UUID source) { return connectors.test(source); }

    @PostMapping("/sync")
    @PreAuthorize("hasAuthority('SOURCES_MANAGE') and hasAuthority('IMPORTS_RUN')")
    public ConnectorService.Synced sync(@PathVariable UUID source, @RequestParam boolean review) { return connectors.sync(source, review); }
}
