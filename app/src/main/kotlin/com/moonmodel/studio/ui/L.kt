package com.moonmodel.studio.ui

import java.util.Locale

/** 界面文字：系统语言是中文时显示中文，否则显示英文。 */
object L {
    val isChinese: Boolean get() = Locale.getDefault().language == "zh"
    fun s(zh: String, en: String): String = if (isChinese) zh else en
}
