package com.platform.application.runtime;
/** V4 attachment metadata, shared by the file action, upload endpoint, handoff relay and inbound file.received. */
public record RuntimeFileRef(String url, String mimeType, String filename, Long size, String s3Key) {}
