package io.github.mesonn.dicomgateway.pull;

import java.util.List;

/**
 * One C-FIND match. Deliberately without patient data: the pull only needs to know which study to move.
 *
 * @param studyInstanceUid  (0020,000D)
 * @param studyDate         (0008,0020) as the PACS sent it, e.g. 20000101 (may be null)
 * @param modalities        (0008,0061) Modalities in Study
 * @param numberOfInstances (0020,1208) Number of Study Related Instances, or null if the PACS did not say
 */
public record FoundStudy(String studyInstanceUid, String studyDate, List<String> modalities, Integer numberOfInstances) {
}
