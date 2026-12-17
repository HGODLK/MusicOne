package com.musicone

/** “MusicOne经典”要下载的一个字体文件；[path] 相对 [ClassicFontPack.ROOT]，文件名带上游版本，换版本不会撞上旧文件。 */
internal data class ClassicFontFile(val path: String, val size: Long, val sha256: String) {
    val name: String get() = path.substringAfterLast('/')
}

/**
 * 经典观感的全部字体：地址、大小与校验值只写在这里。
 * 思源宋体每个字重都含简繁日韩全部字形，靠文字的语言标记切换地区写法，不必按地区各下一套。
 */
internal object ClassicFontPack {
    const val ROOT = "https://raw.githubusercontent.com/HGODLK/MusicOne/main/third-party/"

    val hanRegular = ClassicFontFile("source-han-serif/SourceHanSerifSC-Regular-2.003.otf",
        24_543_332, "78aa7a328fd974df2d688c8a9fd74a33d8334dfa84ab24d9d11efb2ffc464117")
    val hanMedium = ClassicFontFile("source-han-serif/SourceHanSerifSC-Medium-2.003.otf",
        24_805_580, "1d4dc4b757c07034e2412d6edf48f54f94ec7172d4deb3b90a3e4fc9dcb94f5d")
    val hanSemiBold = ClassicFontFile("source-han-serif/SourceHanSerifSC-SemiBold-2.003.otf",
        24_700_532, "faf16caeaf207e1926e01af8d9f1a8e71b0e9d8f51bf3b5d9a78f9f30e7e3e31")
    val latinRegular = ClassicFontFile("source-serif-4/SourceSerif4-Regular-4.005.ttf",
        261_868, "e5a4ee6a3d87bb9024796be390c6771e2a0eb1883dae25effaf57ca01668e24b")
    val latinSemiBold = ClassicFontFile("source-serif-4/SourceSerif4-Semibold-4.005.ttf",
        272_088, "36db62940cb5728b12b1802476dc7fcf4c6c519a7bdd476ba23a4e555fc4655f")
    val latinDisplay = ClassicFontFile("source-serif-4/SourceSerif4Display-Regular-4.005.ttf",
        296_680, "a1788d674713c99e61d4541c85e5cfbc3145c4e746b0185c674a0b15f7313295")
    val arabicRegular = ClassicFontFile("noto-naskh-arabic/NotoNaskhArabic-Regular-2.021.ttf",
        247_336, "6f0a92031367b2f5a2078fe9d24f3433122b61a0bad57c423aad8f3c39aa2e6e")
    val arabicMedium = ClassicFontFile("noto-naskh-arabic/NotoNaskhArabic-Medium-2.021.ttf",
        264_216, "ab1b4aa0f0856f0a722d229d5cddd465012c3acd11e22fd9512682098b7a66dc")
    val arabicSemiBold = ClassicFontFile("noto-naskh-arabic/NotoNaskhArabic-SemiBold-2.021.ttf",
        265_016, "76616e51f5ff1cf4d81a14df6049646911cd4d7e568903a011711c241991624c")

    val files = listOf(hanRegular, hanMedium, hanSemiBold,
        latinRegular, latinSemiBold, latinDisplay,
        arabicRegular, arabicMedium, arabicSemiBold)
    val totalBytes = files.sumOf { it.size }
}
