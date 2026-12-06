package io.github.mesonn.dicomgateway.study;

import java.nio.file.Path;
import java.util.List;

/**
 * One complete study, ready for the DMS: a ZIP file with all instances plus the archive fields.
 *
 * @param zipFile       {@code outgoing/<StudyUID>.zip}
 * @param sha256Base64  SHA-256 of the ZIP file, Base64 of the raw bytes (the DMS expects {@code SHA256:<this>})
 * @param instanceFiles exactly the files in the ZIP: only these may be deleted after a confirmed upload
 * @param sopInstanceUids the images in the ZIP, recorded in the archive registry after a confirmed upload
 */
public record StudyPackage(StudyMetadata metadata, Path zipFile, long zipSize, String sha256Base64, List<Path> instanceFiles,
                           List<String> sopInstanceUids) {
}
