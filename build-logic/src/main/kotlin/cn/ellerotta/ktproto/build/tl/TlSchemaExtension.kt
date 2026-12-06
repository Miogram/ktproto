package cn.ellerotta.ktproto.build.tl

import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property

/** configuration of the `ktproto.tl-schema` plugin */
abstract class TlSchemaExtension {
    /** the `.tl` schema file to generate from */
    abstract val schemaFile: RegularFileProperty

    /** base package of the generated classes */
    abstract val basePackage: Property<String>

    /** optional `.tl` file of earlier layers' constructors that still decode, see [KotlinGenerator] */
    abstract val legacyFile: RegularFileProperty
}
