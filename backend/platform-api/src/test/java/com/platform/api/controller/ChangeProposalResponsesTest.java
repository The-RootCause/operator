package com.platform.api.controller;

import com.platform.application.gitwrite.ChangeProposalResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The shared response mapping every definition change and delete endpoint uses. */
class ChangeProposalResponsesTest {

    @Test
    void staleBaseIsA409WithTheStaleBaseErrorCode() {
        ResponseEntity<Map<String, Object>> response =
                ChangeProposalResponses.toResponseEntity(new ChangeProposalResult.StaleBase("current", "yours"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).containsEntry("errorCode", "STALE_BASE")
                .containsEntry("currentHeadSha", "current")
                .containsEntry("yourBaseSha", "yours");
    }

    @Test
    void directCommitOfADeleteIsA200WithoutABlob() {
        ResponseEntity<Map<String, Object>> response =
                ChangeProposalResponses.toResponseEntity(new ChangeProposalResult.DirectCommit("commit-1", null));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("syncStatus", "CLEAN").containsEntry("sourceBlobSha", null);
    }
}
