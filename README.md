# Nessuki Extensions

Fork de [Y?z?n?](https://github.com/yuzono/anime-extensions) para Nessuki. Conserva el c?digo completo bajo [Apache 2.0](LICENSE) y publica ?nicamente los m?dulos de [la lista de compilaci?n](.github/nessuki-modules.txt). El [README original](UPSTREAM.md) corresponde al proyecto de origen.

## Instalar

A?ade esta URL en los repositorios de extensiones de anime de Nessuki.

```
https://raw.githubusercontent.com/churchesyt/Nessuki-Extensions-Repo/main/index.min.json
```

[Cat?logo, firma y migraci?n](https://github.com/churchesyt/Nessuki-Extensions-Repo) ? [Compilaciones](https://github.com/churchesyt/Nessuki-Extensions/actions/workflows/nessuki.yml)

## HentaiHaven 16.12

La edici?n para Nessuki conserva el paquete y el identificador de fuente de Y?z?n?. Android exige cambiar de firma desinstalando primero la extensi?n original. Guarda una copia de la biblioteca y anota las preferencias antes del cambio. No elimines la aplicaci?n principal ni las series. Si ambos cat?logos ofrecen el mismo paquete, comprueba el origen antes de instalar.

En los ajustes de la fuente elige **HLS Auto**. Esta opci?n deja que el reproductor lea el manifiesto maestro directamente y seleccione el audio. Las opciones de calidad fija siguen utilizando el servidor DASH de Y?z?n?. Prueba un episodio, avanza varios minutos, sal y vuelve a entrar. Comprueba el audio, la posici?n, los subt?tulos y el consumo al cerrar. La reanudaci?n en cada dispositivo requiere verificaci?n.

## Publicar

1. A?ade una ruta como `en/hentaihaven` por l?nea en `.github/nessuki-modules.txt`. Mant?n ah? todos los m?dulos que deban permanecer en el cat?logo. La publicaci?n reconstruye el ?ndice completo de esa lista.
2. Sube el `versionCode` de cada m?dulo modificado por encima de su versi?n publicada. Ejecuta `./gradlew :src:en:hentaihaven:spotlessCheck :src:en:hentaihaven:assembleDebug` para una prueba local con JDK 25 y Android SDK.
3. Los cambios de c?digo en `master` y la ejecuci?n manual de **Nessuki Extensions** compilan los m?dulos seleccionados. El segundo trabajo verifica el certificado, genera ?ndices JSON y protobuf, iconos y sumas SHA-256 y actualiza el cat?logo.
4. Los secretos de Actions son `SIGNING_KEY`, `ALIAS`, `KEY_STORE_PASSWORD`, `KEY_PASSWORD` y `CATALOG_DEPLOY_KEY`. La ?ltima clave solo escribe en el repositorio de distribuci?n. Mant?n una copia privada de la firma y nunca la incluyas en Git.

## Actualizar desde Y?z?n?

El flujo **Compare Yuzono** revisa las novedades cada lunes y admite ejecuci?n manual. Para preparar una integraci?n local, parte de un clon limpio y ejecuta `./sync-yuzono.ps1` en PowerShell. El script crea una rama de revisi?n y deja el merge sin confirmar. Revisa las diferencias en Gradle, c?digo y automatizaciones antes de ejecutar el proyecto. Los flujos originales est?n archivados en `.github/upstream-workflows`. Resuelve los conflictos, verifica las versiones y prueba el resultado antes de integrar en `master`. Para cancelar un merge activo usa `git merge --abort`.
