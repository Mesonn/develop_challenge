package io.github.mesonn.dicomgateway.bridgelink;

import java.time.Clock;
import java.time.Instant;

import io.github.mesonn.dicomgateway.config.ChannelProperties;
import io.github.mesonn.dicomgateway.settings.GatewaySettingsStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** The "Deploy" button: deploys the saved channel settings and remembers the outcome for the UI. */
@Component
public class ChannelDeployer {

    private static final Logger log = LoggerFactory.getLogger(ChannelDeployer.class);

    /**
     * @param at      when the deploy finished
     * @param ok      the channel is STARTED
     * @param message what was deployed, or why it failed
     */
    public record DeployResult(Instant at, boolean ok, String message) {
    }

    private final BridgeLinkClient bridgeLink;
    private final GatewaySettingsStore store;
    private final Clock clock;
    private volatile DeployResult lastResult;

    public ChannelDeployer(BridgeLinkClient bridgeLink, GatewaySettingsStore store, Clock clock) {
        this.bridgeLink = bridgeLink;
        this.store = store;
        this.clock = clock;
    }

    /** Only one deploy at a time: two clicks must not interleave their BridgeLink calls. */
    public synchronized DeployResult deploy() {
        ChannelProperties channel = store.current().channel();
        DeployResult result;
        try {
            String state = bridgeLink.deploy(channel);
            result = new DeployResult(clock.instant(), true, "Channel " + state + ": AE " + channel.aeTitle()
                    + " on port " + channel.dicomPort() + ", allowed senders " + String.join(",",
                    channel.allowedAeTitles()) + ", forwarding to " + channel.ingestUrl());
        } catch (BridgeLinkException | IllegalStateException e) {
            log.warn("Deploying the BridgeLink channel failed: {}", e.getMessage());
            result = new DeployResult(clock.instant(), false, e.getMessage());
        }
        lastResult = result;
        return result;
    }

    /** The last deploy since the app started, or null. */
    public DeployResult lastResult() {
        return lastResult;
    }
}
