# BridgeLink with our small DICOM extension (calling-AE whitelist), compiled against the exact server jars.
FROM innovarhealthcare/bridgelink:26.9.0

USER root
COPY extension/src /tmp/ext/src
# The jar goes into server-lib: DICOMReceiver loads the configuration class with the server class loader.
# (custom-lib is only visible to channel scripts; there the class would silently not be found.)
RUN cd /opt/bridgelink \
 && CP="$(find server-lib extensions -name '*.jar' | tr '\n' ':')" \
 && mkdir -p /tmp/ext/classes \
 && javac --release 17 -cp "$CP" -d /tmp/ext/classes $(find /tmp/ext/src -name '*.java') \
 && jar cf server-lib/gateway-dicom-extension.jar -C /tmp/ext/classes . \
 && printf '\nlogger.gateway.name = io.github.mesonn\nlogger.gateway.level = INFO\n' >> conf/log4j2.properties \
 && rm -rf /tmp/ext
USER bridgelink
