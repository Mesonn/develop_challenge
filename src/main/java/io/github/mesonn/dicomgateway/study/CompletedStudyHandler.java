package io.github.mesonn.dicomgateway.study;

import java.io.IOException;

/** Called once a study is complete (quiet period over). Throwing means "not done, try again later". */
@FunctionalInterface
public interface CompletedStudyHandler {

    void studyComplete(String studyInstanceUid) throws IOException;
}
