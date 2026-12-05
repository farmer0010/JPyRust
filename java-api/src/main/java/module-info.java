module com.jpyrust {
    exports com.jpyrust;

    requires java.net.http;
    requires static io.opentelemetry.api;
    requires static io.opentelemetry.context;
    requires static org.graalvm.nativeimage;
}
