# BiglyBT (moteur Java issu de Vuze/Azureus), interface console sans fenêtre.
# Installateur officiel (GitHub BiglySoftware/BiglyBT, dernière version), installation silencieuse.
# Le module uTP (« uTP Support », azutp) n'est pas dans l'installateur : BiglyBT le télécharge d'habitude
# au premier lancement. Il est posé ici, en dernière version publiée sur plugins.biglybt.com (0.7.8 si la page
# ne répond pas), pour que la case uTP seul (S5) teste vraiment le uTP de BiglyBT. Le paquet .biglybt est un zip
# précédé d'un court en-tête : unzip le lit en le signalant (code 1 = simple avertissement).
FROM eclipse-temurin:21-jre
ARG INSTALLATEUR=https://github.com/BiglySoftware/BiglyBT/releases/latest/download/GitHub_BiglyBT_Installer.sh
ARG AZUTP_DEFAUT=0.7.8
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates unzip && rm -rf /var/lib/apt/lists/* \
 && curl -fsSL --retry 5 -o /tmp/installateur.sh "$INSTALLATEUR" \
 && sh /tmp/installateur.sh -q -dir /opt/biglybt \
 && rm /tmp/installateur.sh \
 && (unzip -p /opt/biglybt/BiglyBT.jar META-INF/MANIFEST.MF 2>/dev/null | sed -n 's/^Implementation-Version: //p' > /opt/biglybt/version.txt || true) \
 && azutp=$(curl -fsSL --retry 5 https://plugins.biglybt.com/ | grep -o 'azutp_[0-9][0-9.]*[0-9]\.biglybt' | head -1) \
 && azutp=${azutp:-azutp_${AZUTP_DEFAUT}.biglybt} \
 && curl -fsSL --retry 5 -o /tmp/azutp.zip "https://files.biglybt.com/plugins/$azutp" \
 && mkdir -p /tmp/azutp && (unzip -q /tmp/azutp.zip -d /tmp/azutp || [ $? -eq 1 ]) \
 && echo "Contenu du paquet $azutp :" && find /tmp/azutp -type f \
 && if [ -d /tmp/azutp/plugins/azutp ]; then cp -r /tmp/azutp/plugins/azutp /opt/biglybt/plugins/; \
    elif [ -d /tmp/azutp/azutp ]; then cp -r /tmp/azutp/azutp /opt/biglybt/plugins/; \
    else mkdir -p /opt/biglybt/plugins/azutp && cp -r /tmp/azutp/. /opt/biglybt/plugins/azutp/; fi \
 && ls /opt/biglybt/plugins/azutp/*.jar \
 && echo "$azutp" > /opt/biglybt/azutp.txt \
 && rm -rf /tmp/azutp /tmp/azutp.zip
# azureus.install.path : sans lui, BiglyBT cherche ses modules partagés (plugins/) dans le dossier courant
# et ne charge pas azutp (vu le 15 déc. : « plugin list » sans azutp).
ENTRYPOINT ["sh", "-c", "exec java -Djava.awt.headless=true -Dazureus.install.path=/opt/biglybt -Dazureus.config.path=$HOME/.biglybt -cp '/opt/biglybt/*' com.biglybt.ui.Main --ui=console"]
