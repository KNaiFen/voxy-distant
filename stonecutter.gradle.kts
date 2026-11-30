plugins { id("dev.kikugie.stonecutter") }

stonecutter {
    handlers { inherit("json5", "json") }
    active("1.21.1-neoforge")
}
