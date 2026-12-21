# Atom Spectra

An Android app for gamma spectrometry, made for [Atom](https://atomspectra.com/) spectrometers. Other spectrometers with an audio output mostly work too, with some limits. [BluZ](https://github.com/Maniak003/BluZ) is supported over Bluetooth, spectrometer part.

## Download

APKs are on the [Releases page](https://github.com/Am6er/AtomSpectra/releases).

## Features

- MCA for audio spectrometers (microphone or a USB audio input)
- AtomSpectra Pro over USB serial
- BluZ over Bluetooth
- Background subtraction using a previously measured background
- Energy calibration from a few points with a polynomial
- Isotope library with decay chains and single lines
- Peak finder that names peaks from the library
- Search mode: live dose rate and count rate over a sliding window
- Dose rate estimate in µSv/h, with a plain linear coefficient or compensated by a sensitivity curve (nano-3, nano-8 and nano-15 profiles included)
- Spectrogram recording, with scrolling, zooming and a spectrum preview and export for a selected time range
- GPS coordinates saved with spectra and spectrograms, track on a map coloured by count rate
- Export to BecquerelMonitor XML, SPE, N42 and CSV

## Screenshots

<p>
  <img src="app-screenshots/Screenshot_20261220-214933.png" width="24%" alt="Spectrum with background">
  <img src="app-screenshots/Screenshot_20261220-215008.png" width="24%" alt="Background subtracted">
  <img src="app-screenshots/Screenshot_20261221-185256.png" width="24%" alt="Isotope list">
  <img src="app-screenshots/Screenshot_20261220-220442.png" width="24%" alt="Zoomed spectrum with isotope lines">
</p>
<p>
  <img src="app-screenshots/Screenshot_20261220-221456.png" width="24%" alt="Search mode">
  <img src="app-screenshots/Screenshot_20261220-215223.png" width="24%" alt="Spectrogram">
  <img src="app-screenshots/Screenshot_20261220-215535.png" width="24%" alt="Spectrogram with spectrum preview">
  <img src="app-screenshots/Screenshot_20261220-215843.png" width="24%" alt="Count rate map">
</p>
