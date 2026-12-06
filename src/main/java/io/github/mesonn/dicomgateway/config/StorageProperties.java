package io.github.mesonn.dicomgateway.config;

import java.nio.file.Path;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where the gateway keeps files ({@code gateway.storage.*}).
 *
 * @param directory base folder; {@code tmp/}, {@code incoming/} and {@code rejected/} are created below it.
 *                  Must be one file system, so that moving a file between them is atomic.
 */
@ConfigurationProperties("gateway.storage")
public record StorageProperties(@DefaultValue("data") Path directory) {
}
