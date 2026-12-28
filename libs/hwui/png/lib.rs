// Copyright (C) 2026 PenguinOS
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//      http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

//! Fast PNG encoder for 8-bit bitmaps, used by `Bitmap::compress`.

use crc32fast::Hasher;
use fdeflate::Compressor;
use std::cell::Cell;
use std::ffi::c_void;
use std::io::{self, Write};

/// Rows fetched from the caller at a time.
const BATCH_ROWS: usize = 16;
/// Size at which compressed data is written out as one IDAT chunk.
const IDAT_SIZE: usize = 64 * 1024;

struct Chunks<'a, W: FnMut(&[u8]) -> bool> {
    write: W,
    idat: Vec<u8>,
    ok: &'a Cell<bool>,
}

impl<W: FnMut(&[u8]) -> bool> Chunks<'_, W> {
    fn put(&mut self, data: &[u8]) {
        self.ok.set(self.ok.get() && (self.write)(data));
    }

    fn chunk(&mut self, kind: &[u8; 4], data: &[u8]) {
        let mut crc = Hasher::new();
        crc.update(kind);
        crc.update(data);
        self.put(&(data.len() as u32).to_be_bytes());
        self.put(kind);
        self.put(data);
        self.put(&crc.finalize().to_be_bytes());
    }

    fn flush_idat(&mut self) {
        if !self.idat.is_empty() {
            let mut data = std::mem::take(&mut self.idat);
            self.chunk(b"IDAT", &data);
            data.clear();
            self.idat = data;
        }
    }
}

// fdeflate panics on write errors, so failures are kept in `ok` instead.
impl<W: FnMut(&[u8]) -> bool> Write for Chunks<'_, W> {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        self.idat.extend_from_slice(data);
        if self.idat.len() >= IDAT_SIZE {
            self.flush_idat();
        }
        Ok(data.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

fn paeth(a: u8, b: u8, c: u8) -> u8 {
    let (ia, ib, ic) = (i16::from(a), i16::from(b), i16::from(c));
    let pa = (ib - ic).abs();
    let pb = (ia - ic).abs();
    let pc = (ia + ib - 2 * ic).abs();
    let bc = if pb <= pc { b } else { c };
    if pa <= pb && pa <= pc {
        a
    } else {
        bc
    }
}

fn filter_row(bpp: usize, prev: &[u8], cur: &[u8], out: &mut [u8]) {
    let n = cur.len();
    let (prev, out) = (&prev[..n], &mut out[..n]);
    for i in 0..bpp {
        out[i] = cur[i].wrapping_sub(prev[i]);
    }
    let left = cur[..n - bpp].iter().zip(&prev[..n - bpp]);
    let here = cur[bpp..].iter().zip(&prev[bpp..]);
    for ((o, (&x, &b)), (&a, &c)) in out[bpp..].iter_mut().zip(here).zip(left) {
        *o = x.wrapping_sub(paeth(a, b, c));
    }
}

/// Encodes an image, dropping the alpha channel when `alpha` is false.
///
/// `read` fills whole rows of unpremultiplied RGBA pixels, starting at the given row.
/// `write` receives the encoded file.
pub fn encode(
    mut read: impl FnMut(u32, &mut [u8]) -> bool,
    write: impl FnMut(&[u8]) -> bool,
    width: u32,
    height: u32,
    alpha: bool,
    srgb: bool,
    icc: &[u8],
) -> bool {
    if width == 0 || height == 0 || width > i32::MAX as u32 || height > i32::MAX as u32 {
        return false;
    }
    let bpp = if alpha { 4 } else { 3 };
    let Some(src_stride) = (width as usize).checked_mul(4) else { return false };
    let stride = width as usize * bpp;

    let ok = Cell::new(true);
    let mut chunks = Chunks { write, idat: Vec::with_capacity(IDAT_SIZE + 64), ok: &ok };
    chunks.put(b"\x89PNG\r\n\x1a\n");
    let mut header = [0; 13];
    header[..4].copy_from_slice(&width.to_be_bytes());
    header[4..8].copy_from_slice(&height.to_be_bytes());
    header[8] = 8;
    header[9] = if alpha { 6 } else { 2 };
    chunks.chunk(b"IHDR", &header);
    if srgb {
        chunks.chunk(b"sRGB", &[0]);
    } else if !icc.is_empty() {
        let mut data = b"Skia\0\0".to_vec();
        data.extend(fdeflate::compress_to_vec(icc));
        chunks.chunk(b"iCCP", &data);
    }

    let Ok(mut out) = Compressor::new(chunks) else { return false };
    let mut pixels = vec![0; src_stride * BATCH_ROWS.min(height as usize)];
    let mut prev = vec![0; stride];
    let mut cur = vec![0; stride];
    let mut line = vec![0; stride + 1];
    line[0] = 4;
    let mut y = 0;
    while y < height {
        let rows = BATCH_ROWS.min((height - y) as usize);
        let batch = &mut pixels[..src_stride * rows];
        if !ok.get() || !read(y, batch) {
            return false;
        }
        for row in batch.chunks_exact(src_stride) {
            if alpha {
                cur.copy_from_slice(row);
            } else {
                for (d, s) in cur.chunks_exact_mut(3).zip(row.chunks_exact(4)) {
                    d.copy_from_slice(&s[..3]);
                }
            }
            filter_row(bpp, &prev, &cur, &mut line[1..]);
            if out.write_data(&line).is_err() {
                return false;
            }
            std::mem::swap(&mut prev, &mut cur);
        }
        y += rows as u32;
    }
    let Ok(mut chunks) = out.finish() else { return false };
    chunks.flush_idat();
    chunks.chunk(b"IEND", &[]);
    ok.get()
}

/// Encodes an image for C++. See `PngEncoder.h`.
///
/// # Safety
///
/// `icc` must point to `icc_len` readable bytes, or `icc_len` must be 0. The callbacks must be
/// safe to call with `ctx`, and `read` must not write past the `len` bytes it is given.
#[no_mangle]
pub unsafe extern "C" fn hwui_png_encode(
    width: u32,
    height: u32,
    alpha: bool,
    srgb: bool,
    icc: *const u8,
    icc_len: usize,
    ctx: *mut c_void,
    read: unsafe extern "C" fn(ctx: *mut c_void, y: u32, rows: *mut u8, len: usize) -> bool,
    write: unsafe extern "C" fn(ctx: *mut c_void, data: *const u8, len: usize) -> bool,
) -> bool {
    let icc = if icc_len == 0 {
        &[][..]
    } else {
        // SAFETY: The caller promises that `icc` points to `icc_len` readable bytes.
        unsafe { std::slice::from_raw_parts(icc, icc_len) }
    };
    encode(
        // SAFETY: The caller promises that `read` accepts `ctx` and stays within the buffer.
        |y, rows| unsafe { read(ctx, y, rows.as_mut_ptr(), rows.len()) },
        // SAFETY: The caller promises that `write` accepts `ctx`.
        |data| unsafe { write(ctx, data.as_ptr(), data.len()) },
        width,
        height,
        alpha,
        srgb,
        icc,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn image(w: usize, h: usize, kind: usize) -> Vec<u8> {
        let mut seed = 1u32;
        (0..w * h * 4)
            .map(|i| match kind {
                0 => 0,
                1 => 255,
                2 => (i / 4 % w + i / 4 / w) as u8,
                _ => {
                    seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
                    (seed >> 24) as u8
                }
            })
            .collect()
    }

    fn save(src: &[u8], w: usize, h: usize, alpha: bool, srgb: bool, icc: &[u8]) -> Vec<u8> {
        let mut file = vec![];
        let read = |y: u32, rows: &mut [u8]| {
            let at = y as usize * w * 4;
            rows.copy_from_slice(&src[at..at + rows.len()]);
            true
        };
        let write = |d: &[u8]| {
            file.extend_from_slice(d);
            true
        };
        assert!(encode(read, write, w as u32, h as u32, alpha, srgb, icc));
        file
    }

    #[test]
    fn decodes_to_same_pixels() {
        for (w, h) in [(1, 1), (1, 40), (2, 3), (3, 16), (17, 17), (300, 200), (1080, 100)] {
            for kind in 0..4 {
                for alpha in [false, true] {
                    let src = image(w, h, kind);
                    let file = save(&src, w, h, alpha, true, &[]);
                    let mut reader = png::Decoder::new(&file[..]).read_info().unwrap();
                    let mut got = vec![0; reader.output_buffer_size()];
                    reader.next_frame(&mut got).unwrap();
                    reader.finish().unwrap();
                    let want: Vec<u8> = if alpha {
                        src
                    } else {
                        src.chunks(4).flat_map(|p| p[..3].to_vec()).collect()
                    };
                    assert!(got == want, "{w}x{h} kind {kind} alpha {alpha}");
                }
            }
        }
    }

    #[test]
    fn keeps_color_profile() {
        let icc: Vec<u8> = (0..700).map(|i| (i * 7) as u8).collect();
        let file = save(&image(5, 5, 2), 5, 5, true, false, &icc);
        let reader = png::Decoder::new(&file[..]).read_info().unwrap();
        assert_eq!(reader.info().icc_profile.as_deref(), Some(&icc[..]));
        assert!(reader.info().srgb.is_none());
    }

    #[test]
    fn reports_failures() {
        assert!(!encode(|_, _| false, |_| true, 9, 9, true, true, &[]));
        assert!(!encode(|_, _| true, |_| false, 9, 9, true, true, &[]));
        assert!(!encode(|_, _| true, |_| true, 0, 9, true, true, &[]));
        let mut left = 3;
        let write = |_: &[u8]| {
            left -= 1;
            left > 0
        };
        assert!(!encode(|_, _| true, write, 900, 900, true, true, &[]));
    }
}
