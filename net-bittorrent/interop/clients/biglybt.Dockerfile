# BiglyBT (moteur Java issu de Vuze/Azureus), interface console sans fenêtre.
# Installateur officiel (GitHub BiglySoftware/BiglyBT, dernière version), installation silencieuse.
FROM eclipse-temurin:21-jre
ARG INSTALLATEUR=https://github.com/BiglySoftware/BiglyBT/releases/latest/download/GitHub_BiglyBT_Installer.sh
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates && rm -rf /var/lib/apt/lists/* \
 && curl -fsSL --retry 5 -o /tmp/installateur.sh "$INSTALLATEUR" \
 && sh /tmp/installateur.sh -q -dir /opt/biglybt \
 && rm /tmp/installateur.sh \
 && (unzip -p /opt/biglybt/BiglyBT.jar META-INF/MANIFEST.MF 2>/dev/null | sed -n 's/^Implementation-Version: //p' > /opt/biglybt/version.txt || true)
ENTRYPOINT ["sh", "-c", "exec java -Djava.awt.headless=true -Dazureus.config.path=$HOME/.biglybt -cp '/opt/biglybt/*' com.biglybt.ui.Main --ui=console"]
