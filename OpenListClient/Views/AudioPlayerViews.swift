import SwiftUI

struct MiniAudioPlayerBar: View {
    @ObservedObject var audio = AudioPlayerManager.shared

    var body: some View {
        if let track = audio.currentTrack {
            HStack(spacing: 12) {
                Image(systemName: "music.note")
                    .font(.subheadline.bold())
                    .foregroundColor(.white)
                    .frame(width: 34, height: 34)
                    .background(
                        LinearGradient(colors: [.purple, .cyan], startPoint: .topLeading, endPoint: .bottomTrailing)
                    )
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))

                VStack(alignment: .leading, spacing: 1) {
                    Text(track.title)
                        .font(.caption.weight(.semibold))
                        .foregroundColor(.primary)
                        .lineLimit(1)
                    if audio.duration > 0 {
                        Text("\(Formatters.duration(audio.currentTime)) / \(Formatters.duration(audio.duration))")
                            .font(.caption2.monospacedDigit())
                            .foregroundColor(.secondary)
                    } else {
                        Text(track.serverName)
                            .font(.caption2)
                            .foregroundColor(.secondary)
                            .lineLimit(1)
                    }
                }

                Spacer()

                Button {
                    audio.togglePlayPause()
                } label: {
                    Image(systemName: audio.isPlaying ? "pause.fill" : "play.fill")
                        .font(.body.bold())
                        .foregroundColor(.primary)
                        .frame(width: 32, height: 32)
                }
                .buttonStyle(.plain)

                Button {
                    audio.stop()
                } label: {
                    Image(systemName: "xmark")
                        .font(.caption.bold())
                        .foregroundColor(.secondary)
                        .frame(width: 28, height: 28)
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .contentShape(Rectangle())
            .onTapGesture {
                audio.showExpandedSheet = true
            }
        }
    }
}

struct ExpandedAudioPlayerSheet: View {
    @ObservedObject var audio = AudioPlayerManager.shared
    @Environment(\.dismiss) private var dismiss
    @State private var isDraggingSlider: Bool = false
    @State private var sliderTime: Double = 0

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientGlassBackground()

                VStack(spacing: 28) {
                    Spacer()

                    ZStack {
                        RoundedRectangle(cornerRadius: 32, style: .continuous)
                            .fill(
                                LinearGradient(
                                    colors: [Color.purple.opacity(0.65), Color.blue.opacity(0.65), Color.cyan.opacity(0.55)],
                                    startPoint: .topLeading,
                                    endPoint: .bottomTrailing
                                )
                            )
                            .shadow(color: .purple.opacity(0.32), radius: 24, x: 0, y: 12)
                        Image(systemName: "waveform")
                            .font(.system(size: 72, weight: .light))
                            .foregroundColor(.white.opacity(0.92))
                    }
                    .frame(width: 220, height: 220)

                    VStack(spacing: 6) {
                        Text(audio.currentTrack?.title ?? "")
                            .font(.title3.bold())
                            .multilineTextAlignment(.center)
                            .lineLimit(2)
                        Text(audio.currentTrack?.serverName ?? "")
                            .font(.subheadline)
                            .foregroundColor(.secondary)
                    }
                    .padding(.horizontal, 24)

                    VStack(spacing: 6) {
                        if let error = audio.errorMessage {
                            Text(error)
                                .font(.caption)
                                .foregroundColor(.red)
                                .lineLimit(2)
                        }
                        Slider(
                            value: Binding(
                                get: {
                                    guard audio.duration > 0 else { return 0 }
                                    return isDraggingSlider ? sliderTime : min(audio.currentTime, audio.duration)
                                },
                                set: { newValue in
                                    sliderTime = newValue
                                    isDraggingSlider = true
                                }
                            ),
                            in: 0...max(audio.duration, 1),
                            onEditingChanged: { editing in
                                if editing {
                                    if !isDraggingSlider {
                                        sliderTime = audio.duration > 0 ? min(audio.currentTime, audio.duration) : 0
                                    }
                                    isDraggingSlider = true
                                } else {
                                    let wasDragging = isDraggingSlider
                                    let target = sliderTime
                                    isDraggingSlider = false
                                    if wasDragging {
                                        audio.seek(to: target)
                                    }
                                }
                            }
                        )
                        .disabled(audio.duration <= 0)
                        .tint(.cyan)
                        HStack {
                            Text(Formatters.duration(isDraggingSlider ? sliderTime : audio.currentTime))
                            Spacer()
                            Text(Formatters.duration(audio.duration))
                        }
                        .font(.caption.monospacedDigit())
                        .foregroundColor(.secondary)
                    }
                    .padding(.horizontal, 28)

                    AdaptiveGlassContainer(spacing: 16) {
                        HStack(spacing: 28) {
                            Button {
                                audio.playPrevious()
                            } label: {
                                Image(systemName: "backward.fill")
                                    .font(.title2)
                                    .frame(width: 52, height: 52)
                                    .adaptiveGlassCircle(interactive: true)
                            }
                            .buttonStyle(.plain)
                            .disabled(audio.currentIndex <= 0 && audio.currentTime <= 3)

                            Button {
                                audio.togglePlayPause()
                            } label: {
                                Image(systemName: audio.isPlaying ? "pause.fill" : "play.fill")
                                    .font(.largeTitle.bold())
                                    .offset(x: audio.isPlaying ? 0 : 2)
                                    .frame(width: 72, height: 72)
                                    .adaptiveGlassCircle(tint: .accentColor.opacity(0.45), interactive: true)
                            }
                            .buttonStyle(.plain)
                            .disabled(audio.currentTrack == nil)

                            Button {
                                audio.playNext()
                            } label: {
                                Image(systemName: "forward.fill")
                                    .font(.title2)
                                    .frame(width: 52, height: 52)
                                    .adaptiveGlassCircle(interactive: true)
                            }
                            .buttonStyle(.plain)
                            .disabled(audio.currentIndex >= audio.queue.count - 1)
                        }
                    }

                    Spacer()
                }
            }
            .navigationTitle("正在播放")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("收起") { dismiss() }
                }
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("停止", role: .destructive) {
                        audio.stop()
                        dismiss()
                    }
                }
            }
        }
    }
}
