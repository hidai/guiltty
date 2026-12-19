//! Turns terminal colors into ARGB values for the UI.

use alacritty_terminal::term::color::Colors;
use alacritty_terminal::vte::ansi::{Color, NamedColor, Rgb};

/// The Tango palette, as in the Googlebook terminal's "Standard Dark" scheme.
const BASE16: [u32; 16] = [
    0x2E3436, 0xCC0000, 0x4E9A06, 0xC4A000, 0x3465A4, 0x75507B, 0x06989A, 0xD3D7CF,
    0x555753, 0xEF2929, 0x8AE234, 0xFCE94F, 0x729FCF, 0xAD7FA8, 0x34E2E2, 0xEEEEEC,
];
const DEFAULT_FG: u32 = 0xFFFFFF;
const DEFAULT_BG: u32 = 0x000000;

fn rgb(c: Rgb) -> u32 {
    (c.r as u32) << 16 | (c.g as u32) << 8 | c.b as u32
}

fn default_indexed(i: usize) -> u32 {
    match i {
        0..16 => BASE16[i],
        16..232 => {
            let i = i - 16;
            let level = |v: usize| if v == 0 { 0 } else { (55 + v * 40) as u32 };
            level(i / 36) << 16 | level(i / 6 % 6) << 8 | level(i % 6)
        }
        _ => {
            let v = (8 + (i - 232) * 10) as u32;
            v << 16 | v << 8 | v
        }
    }
}

/// Colors set by the remote side (OSC 4/10/11) win over our defaults.
fn indexed(colors: &Colors, i: usize) -> u32 {
    colors[i].map(rgb).unwrap_or_else(|| default_indexed(i))
}

fn named(colors: &Colors, n: NamedColor) -> u32 {
    let i = n as usize;
    if let Some(c) = colors[i] {
        return rgb(c);
    }
    match n {
        NamedColor::Foreground | NamedColor::BrightForeground | NamedColor::Cursor => DEFAULT_FG,
        NamedColor::Background => DEFAULT_BG,
        NamedColor::DimForeground => dim(DEFAULT_FG),
        NamedColor::DimBlack
        | NamedColor::DimRed
        | NamedColor::DimGreen
        | NamedColor::DimYellow
        | NamedColor::DimBlue
        | NamedColor::DimMagenta
        | NamedColor::DimCyan
        | NamedColor::DimWhite => dim(indexed(colors, i - NamedColor::DimBlack as usize)),
        _ => indexed(colors, i),
    }
}

pub fn default_bg(colors: &Colors) -> u32 {
    named(colors, NamedColor::Background)
}

pub fn resolve(colors: &Colors, c: Color) -> u32 {
    match c {
        Color::Named(n) => named(colors, n),
        Color::Spec(c) => rgb(c),
        Color::Indexed(i) => indexed(colors, i as usize),
    }
}

/// Bold text uses the bright version of the eight basic colors.
pub fn bold(c: Color) -> Color {
    match c {
        Color::Named(n) => Color::Named(n.to_bright()),
        Color::Indexed(i) if i < 8 => Color::Indexed(i + 8),
        c => c,
    }
}

pub fn dim(c: u32) -> u32 {
    let ch = |shift: u32| ((c >> shift & 0xFF) * 2 / 3) << shift;
    ch(16) | ch(8) | ch(0)
}

pub fn argb(c: u32) -> i32 {
    (0xFF00_0000 | c) as i32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cube_and_gray() {
        assert_eq!(default_indexed(16), 0x000000);
        assert_eq!(default_indexed(231), 0xFFFFFF);
        assert_eq!(default_indexed(196), 0xFF0000);
        assert_eq!(default_indexed(232), 0x080808);
        assert_eq!(default_indexed(255), 0xEEEEEE);
    }
}
