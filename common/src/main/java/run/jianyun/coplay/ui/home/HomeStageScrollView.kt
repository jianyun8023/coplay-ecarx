// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.home

import android.content.Context
import android.util.AttributeSet
import android.widget.ScrollView

/** Measures the dashboard against the area left by the header and system bars. */
internal class HomeStageScrollView(context: Context, attrs: AttributeSet) : ScrollView(context, attrs) {
    var onMeasureViewport: ((width: Int, height: Int) -> Unit)? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY &&
            MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY
        ) {
            onMeasureViewport?.invoke(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
