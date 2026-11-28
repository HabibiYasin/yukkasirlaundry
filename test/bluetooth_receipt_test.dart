import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:printing/printing.dart';
import 'package:yuk_kasir/bluetooth_receipt.dart';

void main() {
  test(
    'raster uses black bits with transparent and padding pixels left white',
    () {
      final pixels = Uint8List(9 * 4);
      for (final column in [0, 7, 8]) {
        pixels[column * 4 + 3] = 255;
      }
      pixels.setAll(4, [255, 255, 255, 255]);

      final blocks = thermalRasterBlocks(PdfRaster(9, 1, pixels)).toList();

      expect(blocks, [
        [0x1B, 0x40, 0x1B, 0x61, 1],
        [0x1D, 0x76, 0x30, 0, 2, 0, 1, 0, 0x81, 0x80],
        [0x1B, 0x64, 3],
      ]);
    },
  );

  test('a 384-dot printer receives raster strips below its 2 KB buffer', () {
    final pixels = Uint8List(384 * 25 * 4)..last = 255;
    final blocks = thermalRasterBlocks(PdfRaster(384, 25, pixels)).toList();

    expect(blocks, hasLength(4));
    expect(blocks[1].take(8), [0x1D, 0x76, 0x30, 0, 48, 0, 24, 0]);
    expect(blocks[1], hasLength(8 + 48 * 24));
    expect(blocks[2].take(8), [0x1D, 0x76, 0x30, 0, 48, 0, 1, 0]);
    expect(blocks[2].last, 1);
  });
}
