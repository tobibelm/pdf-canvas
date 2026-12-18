package android.content.res

/** App-Assets liegen am PC im Klassenpfad (android/app/src/main/assets bzw. in den Bibliotheken). */
class AssetManager {
    fun open(path: String): java.io.InputStream =
        AssetManager::class.java.classLoader.getResourceAsStream(path) ?: throw java.io.FileNotFoundException(path)
}
