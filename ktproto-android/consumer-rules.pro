# libktproto binds its functions to these native methods by name
-keepclasseswithmembernames,includedescriptorclasses class cn.ellerotta.ktproto.crypto.NativeCrypto {
    native <methods>;
}
