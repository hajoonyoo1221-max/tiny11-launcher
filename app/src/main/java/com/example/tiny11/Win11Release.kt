package com.example.tiny11

import android.app.AlertDialog
import android.content.Context

/**
 * 앱에서 고를 수 있는 Windows 11 (Tiny11) 이미지 목록.
 * 모두 archive.org 의 tiny-11-NTDEV 항목에 있는 NTDEV 배포 ISO 이다.
 *
 * bytes 는 archive.org 목록에 표시된 대략적인 크기다 (안내와 공간 확인용).
 * 실제 크기는 다운로드할 때 서버에서 다시 확인한다.
 *
 * 이 앱의 QEMU 는 qemu-system-x86_64 라서 x64 ISO 만 넣었다.
 * (같은 항목의 "tiny11a64 r1.iso" 는 ARM64 용이라 이 앱으로는 부팅되지 않는다.)
 */
data class Win11Release(
    val id: String,
    val name: String,
    /** archive.org 에 올라가 있는 원래 파일 이름 (Download 폴더에서 찾을 때 씀) */
    val originalName: String,
    val bytes: Long,
    val note: String,
    val recommended: Boolean = false,
) {
    val url: String get() = BASE + originalName.encodeForUrl()

    /** 앱 저장소에 저장할 파일 이름 */
    val fileName: String get() = "tiny11-$id.iso"

    val sizeText: String get() = "%.1f GB".format(bytes / (1L shl 30).toDouble())

    companion object {
        private const val BASE = "https://archive.org/download/tiny-11-NTDEV/"

        private fun String.encodeForUrl(): String =
            replace("%", "%25").replace(" ", "%20").replace("(", "%28").replace(")", "%29")

        val all: List<Win11Release> = listOf(
            Win11Release(
                id = "b1", name = "Tiny11 B1",
                originalName = "tiny11 b1.iso",
                bytes = 3_072L shl 20,
                note = "가장 작은 다운로드. 첫 빌드라 버그가 남아 있을 수 있습니다.",
            ),
            Win11Release(
                id = "b2", name = "Tiny11 B2",
                originalName = "tiny11 b2.iso",
                bytes = 3_686L shl 20,
                note = "B1 의 문제를 고친 버전. 설치 중 TPM/보안 부팅 검사에 걸릴 수 있습니다.",
            ),
            Win11Release(
                id = "b2-nosysreq", name = "Tiny11 B2 (요구 사항 제거)",
                originalName = "tiny11 b2(no sysreq).iso",
                bytes = 3_686L shl 20,
                note = "추천: TPM·보안 부팅 검사를 뺀 B2. QEMU 처럼 TPM 이 없는 가상 머신에 맞습니다.",
                recommended = true,
            ),
            Win11Release(
                id = "23h2", name = "Tiny11 23H2 x64",
                originalName = "tiny11 23H2 x64.iso",
                bytes = 4_301L shl 20,
                note = "가장 최신. 그만큼 무거워서 폰에서는 설치와 실행이 가장 느립니다.",
            ),
        )

        val default: Win11Release get() = all.first { it.recommended }

        fun byId(id: String?): Win11Release = all.firstOrNull { it.id == id } ?: default

        fun selected(ctx: Context): Win11Release = byId(Prefs.get(ctx).getString(Prefs.RELEASE, null))

        fun select(ctx: Context, r: Win11Release) {
            Prefs.get(ctx).edit().putString(Prefs.RELEASE, r.id).apply()
        }

        /** 버전 고르는 창. 고르면 저장하고 onPick 을 부른다. */
        fun showPicker(ctx: Context, onPick: (Win11Release) -> Unit) {
            val cur = all.indexOf(selected(ctx))
            val labels = all.map { r ->
                (if (r.recommended) "★ " else "") + "${r.name} · ${r.sizeText}\n${r.note}"
            }.toTypedArray<CharSequence>()
            AlertDialog.Builder(ctx)
                .setTitle("Windows 11 버전 선택")
                .setSingleChoiceItems(labels, cur) { d, which ->
                    val r = all[which]
                    select(ctx, r)
                    d.dismiss()
                    onPick(r)
                }
                .setNegativeButton("취소", null)
                .show()
        }
    }
}
