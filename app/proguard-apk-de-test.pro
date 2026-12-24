# PF-A4 : règles de l'APK de TEST de la variante « optimiseeTests » (pas de l'appli, jamais de l'APK publié).
#
# L'outil de test de Compose embarque le cadre de vérification d'accessibilité de Google
# (com.google.android.apps.common.testing.accessibility.framework), écrit avec AutoValue. Ses classes
# portent les annotations @AutoValue et @AutoValue.Builder, qui ne servent qu'à la compilation et ne
# sont pas livrées avec lui : R8 les signale comme classes manquantes et refuse de construire l'APK de
# test (vu le 24 déc. dès qu'un test lit l'arbre de sémantique). Rien ne les lit à l'exécution.
-dontwarn com.google.auto.value.**
