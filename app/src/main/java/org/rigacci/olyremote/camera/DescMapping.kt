package org.rigacci.olyremote.camera

import org.rigacci.olyremote.opc.PropDesc

/**
 * Turns the camera's property descriptions (get_camprop desclist) into the
 * widget model, using the same label tables as the mockup:
 *
 * - property missing from the desclist (or without a value) -> UNAVAILABLE, "-.-"
 * - <attribute>get</attribute>, or no set_camprop command for it -> READ_ONLY:
 *   greyed out, current value still shown
 * - an <enum> with a single value (e.g. expcomp in M mode: "0.0") -> READ_ONLY,
 *   showing that value
 * - <attribute>getset</attribute> -> ENABLED, options from its <enum>
 */
object DescMapping {

    private class Spec(
        val property: CameraProperty,
        val title: String,
        val options: (List<String>) -> List<PropertyOption>,
    )

    private val SPECS = listOf(
        Spec(CameraProperty.ISO_SPEED_VALUE, "ISO sensitivity", PropertyLabels::textOptions),
        Spec(CameraProperty.SHUT_SPEED_VALUE, "Shutter speed", PropertyLabels::shutterOptions),
        Spec(CameraProperty.FOCAL_VALUE, "Aperture (f-stop)", PropertyLabels::textOptions),
        Spec(CameraProperty.WB_VALUE, "White balance", PropertyLabels::wbOptions),
        Spec(CameraProperty.EXP_COMP, "Exposure compensation", PropertyLabels::textOptions),
        Spec(CameraProperty.DRIVE_MODE, "Drive mode", PropertyLabels::driveOptions),
    )

    /** The option (labels) for a single [value] of [property], e.g. a live value from the stream. */
    fun optionFor(property: CameraProperty, value: String): PropertyOption? =
        SPECS.firstOrNull { it.property == property }?.options?.invoke(listOf(value))?.firstOrNull()

    /** zoominfo only arrives with the RTP stream; until then it is unavailable. */
    val ZOOM_UNAVAILABLE = RangeParam(
        CameraProperty.ZOOM_INFO, "Zoom (focal length)",
        value = 0, min = 0, max = 0, state = WidgetState.UNAVAILABLE,
    )

    /**
     * @param props the parsed desclist, by property name
     * @param canSet whether set_camprop supports a property (from the command list)
     * @param zoom the current zoom widget, kept as is (it comes from the stream)
     */
    fun params(
        props: Map<String, PropDesc>,
        canSet: (String) -> Boolean,
        zoom: RangeParam = ZOOM_UNAVAILABLE,
    ): List<CameraParam> = SPECS.map { spec -> enumParam(spec, props[spec.property.apiName], canSet) } + zoom

    private fun enumParam(spec: Spec, desc: PropDesc?, canSet: (String) -> Boolean): EnumParam {
        val value = desc?.value?.takeIf { it.isNotEmpty() } ?: desc?.values?.singleOrNull()
        if (desc == null || value.isNullOrEmpty()) {
            return EnumParam(spec.property, spec.title, emptyList(), currentKey = "", state = WidgetState.UNAVAILABLE)
        }
        val options = spec.options(desc.values)
        // For drivemode one value may map to two entries (lowvib-selftimer 12 s / 2 s):
        // the camera's value alone cannot tell them apart, so the first one is shown.
        val match = options.firstOrNull { it.apiValue == value }
        return EnumParam(
            property = spec.property,
            title = spec.title,
            options = options,
            currentKey = match?.key ?: value,
            state = if (desc.readOnly || !canSet(spec.property.apiName) || desc.values.size <= 1)
                WidgetState.READ_ONLY else WidgetState.ENABLED,
            fallback = if (match == null) spec.options(listOf(value)).firstOrNull() else null,
        )
    }
}
