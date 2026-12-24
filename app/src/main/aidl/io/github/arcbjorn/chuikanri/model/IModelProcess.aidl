package io.github.arcbjorn.chuikanri.model;

import io.github.arcbjorn.chuikanri.model.IModelReply;

/** One caller, one model, one request at a time. Only this app can bind to it. */
interface IModelProcess {
    int pid();
    /** Memory of this process in KB. */
    long memory();
    oneway void load(String path, String name, boolean gpu, String cacheDir, IModelReply reply);
    oneway void generate(String system, String user, @nullable String schema, int maxTokens, long timeoutMillis, IModelReply reply);
    oneway void cancel();
    oneway void exit();
}
