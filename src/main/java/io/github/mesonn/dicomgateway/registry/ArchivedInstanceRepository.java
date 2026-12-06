package io.github.mesonn.dicomgateway.registry;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Spring Data writes the SQL: the method names and the query below are all the code there is. */
interface ArchivedInstanceRepository extends JpaRepository<ArchivedInstance, String> {

    @Query("select distinct a.documentId from ArchivedInstance a where a.studyInstanceUid = :study order by a.documentId")
    List<String> documentIds(@Param("study") String studyInstanceUid);

    long countByStudyInstanceUid(String studyInstanceUid);
}
