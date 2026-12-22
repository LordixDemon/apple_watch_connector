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
