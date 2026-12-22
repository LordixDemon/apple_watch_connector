//! RTL8852CE 0bda:5852, Windows OEM package 1.10.1058.3002.
//! Only accept this RTBTCore layout: two single-snippet cuts, empty second
//! section, project 25. Never reinterpret other v2 layouts as this package.
use std::io;

pub(super) fn unpatched(version: &[u8]) -> bool {
    // USB RTL8852C ROM signature (Linux btrtl IC_INFO).
    version == [0, 0x0c, 0x0c, 0, 0x0c, 0x5d, 0, 0x52, 0x88]
}

pub(super) fn select(image: &[u8], rom: u8) -> io::Result<Vec<u8>> {
    let invalid = || io::Error::other("Unsupported RTL8852CE OEM firmware or ROM cut");
    const HEADER: &[u8] = b"RTBTCore\x48\xb0\x34\x01\x13\x0e\x03\x00\x02\0\0\0";
    // Section 1, length 119450, two snippets. Each descriptor has
    // ECO = ROM + 1, priority 15, two reserved bytes and a LE u32 size.
    if image.len() != 119497
        || !image.starts_with(HEADER)
        || image[20..32] != [1, 0, 0, 0, 0x9a, 0xd2, 1, 0, 2, 0, 0, 0]
        || image[32..40] != [1, 15, 0, 0, 0x7d, 0xca, 0, 0]
        || image[51877..51885] != [2, 15, 0, 0, 9, 8, 1, 0]
        || image[119478..] != [8, 0, 0, 0, 0, 0, 0, 0, 0xff, 2, 1, 1, 25, 1, 0, 0x51, 4, 0xfd, 0x77]
    {
        return Err(invalid());
    }
    // Pin the tested OEM image for accidental corruption detection.
    // Authenticity still depends on the installed Windows driver package.
    let mut crc = u32::MAX;
    for &byte in image {
        crc ^= u32::from(byte);
        for _ in 0..8 {
            crc = (crc >> 1) ^ if crc & 1 == 0 { 0 } else { 0xedb8_8320 };
        }
    }
    if !crc != 0xeef9_f892 {
        return Err(invalid());
    }
    let (data, trailer) = match rom {
        0 => (&image[40..51877], [0x87, 0x28, 0x86, 1]),
        1 => (&image[51885..119478], [0x0d, 0xed, 0xbb, 1]),
        _ => return Err(invalid()),
    };
    if !data.ends_with(&trailer) {
        return Err(invalid());
    }
    // RTBTCore snippets are complete. Do not overwrite their version.
    Ok(data.to_vec())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_unpatched_8852c() {
        let mut v = [0, 12, 12, 0, 12, 0x5d, 0, 0x52, 0x88];
        assert!(unpatched(&v));
        for i in 0..v.len() {
            v[i] ^= 1;
            assert!(!unpatched(&v));
            v[i] ^= 1;
        }
    }

    fn crc32(bytes: &[u8]) -> u32 {
        let mut crc = u32::MAX;
        for &byte in bytes {
            crc ^= u32::from(byte);
            for _ in 0..8 {
                crc = (crc >> 1) ^ if crc & 1 == 0 { 0 } else { 0xedb8_8320 };
            }
        }
        !crc
    }

    fn crc32_linear_diff(mut diff: [u8; 4], suffix_len: usize) -> u32 {
        let mut crc = 0u32;
        for byte in diff.iter_mut() {
            crc ^= u32::from(*byte);
            for _ in 0..8 {
                crc = (crc >> 1) ^ if crc & 1 == 0 { 0 } else { 0xedb8_8320 };
            }
        }
        for _ in 0..suffix_len {
            for _ in 0..8 {
                crc = (crc >> 1) ^ if crc & 1 == 0 { 0 } else { 0xedb8_8320 };
            }
        }
        crc
    }

    fn forge_crc32(image: &mut [u8], pos: usize, target: u32) {
        image[pos..pos + 4].fill(0);
        let delta = crc32(image) ^ target;
        let suffix_len = image.len() - (pos + 4);
        // Solve A * x = delta over GF(2) where column j is the CRC delta for flipping bit j.
        let mut rows = [0u32; 32];
        for j in 0..32usize {
            let mut mask = [0u8; 4];
            mask[j / 8] = 1 << (j % 8);
            let col = crc32_linear_diff(mask, suffix_len);
            for r in 0..32usize {
                if (col >> r) & 1 != 0 {
                    rows[r] |= 1 << j;
                }
            }
        }
        let mut rhs = delta;
        let mut pivot_cols = [0usize; 32];
        for r in 0..32usize {
            let pivot = (r..32).find(|&k| (rows[k] >> r) & 1 != 0).expect("invertible CRC matrix");
            rows.swap(r, pivot);
            let bit_r = (rhs >> r) & 1;
            let bit_p = (rhs >> pivot) & 1;
            if bit_r != bit_p {
                rhs ^= (1 << r) | (1 << pivot);
            }
            pivot_cols[r] = r;
            for k in 0..32usize {
                if k != r && (rows[k] >> r) & 1 != 0 {
                    rows[k] ^= rows[r];
                    if (rhs >> r) & 1 != 0 {
                        rhs ^= 1 << k;
                    }
                }
            }
        }
        for i in 0..32usize {
            if (rhs >> i) & 1 != 0 {
                let j = pivot_cols[i];
                image[pos + (j / 8)] ^= 1 << (j % 8);
            }
        }
        assert_eq!(crc32(image), target);
    }

    fn synthetic_image() -> Vec<u8> {
        let mut image = vec![0u8; 119_497];
        image[..20].copy_from_slice(b"RTBTCore\x48\xb0\x34\x01\x13\x0e\x03\x00\x02\0\0\0");
        image[20..32].copy_from_slice(&[1, 0, 0, 0, 0x9a, 0xd2, 1, 0, 2, 0, 0, 0]);
        image[32..40].copy_from_slice(&[1, 15, 0, 0, 0x7d, 0xca, 0, 0]);
        image[51_873..51_877].copy_from_slice(&[0x87, 0x28, 0x86, 1]);
        image[51_877..51_885].copy_from_slice(&[2, 15, 0, 0, 9, 8, 1, 0]);
        image[119_474..119_478].copy_from_slice(&[0x0d, 0xed, 0xbb, 1]);
        image[119_478..].copy_from_slice(&[
            8, 0, 0, 0, 0, 0, 0, 0, 0xff, 2, 1, 1, 25, 1, 0, 0x51, 4, 0xfd, 0x77,
        ]);
        forge_crc32(&mut image, 40, 0xeef9_f892);
        image
    }

    #[test]
    fn select_accepts_valid_synthetic_cuts_and_rejects_invalid_inputs() {
        let image = synthetic_image();
        assert_eq!(select(&image, 0).unwrap(), image[40..51_877]);
        assert_eq!(select(&image, 1).unwrap(), image[51_885..119_478]);

        // Empty, truncated, and oversized lengths.
        assert!(select(&[], 0).is_err());
        assert!(select(&image[..119_496], 0).is_err());
        let mut oversized = image.clone();
        oversized.push(0);
        assert!(select(&oversized, 1).is_err());

        // Unsupported ROM cuts.
        assert!(select(&image, 2).is_err());
        assert!(select(&image, 255).is_err());

        // Wrong header (both raw and with re-forged CRC).
        let mut wrong_header = image.clone();
        wrong_header[0] ^= 1;
        assert!(select(&wrong_header, 0).is_err());
        forge_crc32(&mut wrong_header, 40, 0xeef9_f892);
        assert!(select(&wrong_header, 0).is_err());

        // Wrong CRC.
        let mut wrong_crc = image.clone();
        wrong_crc[100] ^= 1;
        assert!(select(&wrong_crc, 0).is_err());
        assert!(select(&wrong_crc, 1).is_err());

        // Corrupted cut 0 and cut 1 trailers even with re-forged CRC.
        let mut bad_trailer_0 = image.clone();
        bad_trailer_0[51_873] ^= 1;
        forge_crc32(&mut bad_trailer_0, 40, 0xeef9_f892);
        assert!(select(&bad_trailer_0, 0).is_err());
        assert!(select(&bad_trailer_0, 1).is_ok());

        let mut bad_trailer_1 = image.clone();
        bad_trailer_1[119_477] ^= 1;
        forge_crc32(&mut bad_trailer_1, 40, 0xeef9_f892);
        assert!(select(&bad_trailer_1, 1).is_err());
        assert!(select(&bad_trailer_1, 0).is_ok());
    }

    #[cfg(target_os = "windows")]
    #[test]
    #[ignore = "requires installed Windows RTL8852CE OEM firmware"]
    fn installed_image() {
        let mut image = std::fs::read(std::path::PathBuf::from(
            std::env::var_os("SystemRoot").unwrap()
        ).join("rtl8852c_mp_chip_bt40_fw_asic_rom_patch_new")).unwrap();
        assert_eq!(select(&image, 0).unwrap(), image[40..51877]);
        assert_eq!(select(&image, 1).unwrap(), image[51885..119478]);
        assert!(select(&image, 2).is_err());
        assert!(select(&image, 255).is_err());
        for end in 0..image.len() {
            assert!(select(&image[..end], 1).is_err());
        }
        for pos in [0, 16, 24, 32, 36, 4096, 51877, 51881, 60000, 119474, 119478, 119490, 119496] {
            image[pos] ^= 1;
            assert!(select(&image, 1).is_err());
            image[pos] ^= 1;
        }
    }
}
