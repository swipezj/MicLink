use std::collections::VecDeque;
use std::sync::{Arc, Mutex};

pub const SAMPLES: usize = 480;
const START: usize = 3 * SAMPLES;
const LIMIT: usize = 8 * SAMPLES;
pub type Queue = Arc<Mutex<Buffer>>;

pub struct Buffer {
    pcm: VecDeque<i16>,
    #[cfg(any(windows, test))]
    playing: bool,
    pub drops: usize,
    pub underruns: usize,
}

impl Buffer {
    pub fn new() -> Self {
        Self {
            pcm: VecDeque::with_capacity(LIMIT),
            #[cfg(any(windows, test))]
            playing: false,
            drops: 0,
            underruns: 0,
        }
    }

    pub fn push(&mut self, frame: &[i16; SAMPLES]) {
        if self.pcm.len() + SAMPLES > LIMIT {
            let discard = self.pcm.len() + SAMPLES - START;
            self.pcm.drain(..discard);
            self.drops += 1;
        }
        self.pcm.extend(frame);
    }

    #[cfg(any(windows, test))]
    pub fn render(&mut self, out: &mut [f32], channels: usize) {
        if !self.playing {
            self.playing = self.pcm.len() >= START;
        }
        for group in out.chunks_mut(channels) {
            let value = if self.playing {
                match self.pcm.pop_front() {
                    Some(x) => f32::from(x) / 32768.0,
                    None => {
                        self.playing = false;
                        self.underruns += 1;
                        0.0
                    }
                }
            } else {
                0.0
            };
            group.fill(value);
        }
    }
}

#[cfg(windows)]
pub fn open(
    queue: Queue,
    failed: Arc<std::sync::atomic::AtomicBool>,
) -> crate::Result<cpal::Stream> {
    use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
    let mut devices = cpal::default_host().output_devices()?.filter(|device| {
        device.name().is_ok_and(|s| {
            let name = s.to_ascii_lowercase();
            name.starts_with("cable input") && name.contains("vb-audio")
        })
    });
    let device = devices
        .next()
        .ok_or("CABLE Input (VB-Audio) missing. Install VB-CABLE or use --meter.")?;
    if devices.next().is_some() {
        return Err("Multiple CABLE Input devices. Disable duplicates first.".into());
    }
    let cfg = device.default_output_config()?;
    if cfg.sample_rate().0 != 48000 || cfg.sample_format() != cpal::SampleFormat::F32 {
        return Err(
            "Set CABLE Input to 48 kHz in Windows sound settings (WASAPI shared mode).".into(),
        );
    }
    println!(
        "Output: {} / {} ch / 48000 Hz",
        device.name()?,
        cfg.channels()
    );
    let channels = usize::from(cfg.channels());
    let stream = device.build_output_stream(
        &cfg.into(),
        move |out: &mut [f32], _| {
            if let Ok(mut buffer) = queue.try_lock() {
                buffer.render(out, channels);
            } else {
                out.fill(0.0);
            }
        },
        move |_| failed.store(true, std::sync::atomic::Ordering::Release),
        None,
    )?;
    stream.play()?;
    Ok(stream)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn prefill_and_channel_duplication() {
        let mut b = Buffer::new();
        let mut out = [1.0; 4];
        b.push(&[16384; SAMPLES]);
        b.render(&mut out, 2);
        assert_eq!(out, [0.0; 4]);
        b.push(&[0; SAMPLES]);
        b.push(&[0; SAMPLES]);
        b.render(&mut out, 2);
        assert_eq!(out, [0.5; 4]);
    }

    #[test]
    fn overflow_catches_up_to_recent_audio() {
        let mut b = Buffer::new();
        for n in 1..=9 {
            b.push(&[n; SAMPLES]);
        }
        assert_eq!(b.pcm.len(), START);
        assert_eq!(b.pcm.front(), Some(&7));
        assert_eq!(b.drops, 1);
    }

    #[test]
    fn recovers_from_starvation() {
        let mut b = Buffer::new();
        for _ in 0..3 {
            b.push(&[i16::MIN; SAMPLES]);
        }
        let mut out = [1.0; START + 1];
        b.render(&mut out, 1);
        assert_eq!(out[START - 1], -1.0);
        assert_eq!(out[START], 0.0);
        assert_eq!(b.underruns, 1);
        b.push(&[1; SAMPLES]);
        b.render(&mut out, 1);
        assert!(out.iter().all(|v| *v == 0.0));
    }
}
