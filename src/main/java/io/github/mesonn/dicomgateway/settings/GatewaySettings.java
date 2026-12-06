package io.github.mesonn.dicomgateway.settings;

import io.github.mesonn.dicomgateway.config.ChannelProperties;
import io.github.mesonn.dicomgateway.config.PullProperties;

/** Everything the UI can change: the BridgeLink channel (Part A) and the pull (Part B). */
public record GatewaySettings(ChannelProperties channel, PullProperties pull) {
}
