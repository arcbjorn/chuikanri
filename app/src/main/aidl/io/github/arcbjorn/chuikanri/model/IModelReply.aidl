package io.github.arcbjorn.chuikanri.model;

oneway interface IModelReply {
    void done(String text, long millis, boolean complete);
    /** The name of an EngineError and nothing else, because messages from the runtime may quote input. */
    void failed(String error);
}
