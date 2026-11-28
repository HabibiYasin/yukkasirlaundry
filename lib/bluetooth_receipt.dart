import 'dart:math' as math;

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:printing/printing.dart';

import 'laundry_receipt.dart';

typedef _PairedPrinter = ({String name, String address});

class BluetoothReceipt {
  static const _channel = MethodChannel('yuk_kasir/bluetooth_receipt');

  static Future<String?> print(
    BuildContext context,
    Map<String, dynamic> order,
  ) async {
    final devices = await _channel.invokeListMethod<Map<Object?, Object?>>(
      'pairedPrinters',
    );
    if (!context.mounted) return null;
    final printers = [
      for (final device in devices ?? const <Map<Object?, Object?>>[])
        (name: device['name'] as String, address: device['address'] as String),
    ];
    if (printers.isEmpty) {
      throw const FormatException(
        'Pasangkan printer di setelan Bluetooth Android, lalu coba lagi.',
      );
    }

    final printer = await showDialog<_PairedPrinter>(
      context: context,
      builder: (dialogContext) => SimpleDialog(
        title: const Text('Pilih printer thermal'),
        children: [
          for (final printer in printers)
            SimpleDialogOption(
              onPressed: () => Navigator.pop(dialogContext, printer),
              child: Text(printer.name),
            ),
        ],
      ),
    );
    if (printer == null || !context.mounted) return null;

    final receipt = await buildThermalLaundryPdf(order);
    // Leave room for the Android PDF renderer to round the page width.
    final raster = await Printing.raster(receipt.bytes, dpi: 166).single;
    if (!context.mounted) return null;
    await _channel.invokeMethod<void>('print', {
      'address': printer.address,
      'blocks': thermalRasterBlocks(raster).toList(),
    });
    return printer.name;
  }
}

Iterable<Uint8List> thermalRasterBlocks(PdfRaster raster) sync* {
  const paperWidthDots = 384;
  const rowsPerBlock = 24;
  if (raster.width < 1 || raster.width > paperWidthDots || raster.height < 1) {
    throw const FormatException('Ukuran gambar nota thermal tidak didukung.');
  }
  final rowBytes = (raster.width + 7) ~/ 8;
  final pixels = raster.pixels;
  yield Uint8List.fromList([0x1B, 0x40, 0x1B, 0x61, 1]); // Reset and center.
  for (var top = 0; top < raster.height; top += rowsPerBlock) {
    final rows = math.min(rowsPerBlock, raster.height - top);
    final block = Uint8List(8 + rowBytes * rows);
    block.setAll(0, [0x1D, 0x76, 0x30, 0, rowBytes, 0, rows, 0]);
    for (var row = 0; row < rows; row++) {
      final start = (top + row) * raster.width * 4;
      for (var column = 0; column < raster.width; column++) {
        final offset = start + column * 4;
        final luminance =
            (299 * pixels[offset] +
                587 * pixels[offset + 1] +
                114 * pixels[offset + 2]) ~/
            1000;
        final alpha = pixels[offset + 3];
        final shadeOnPaper = luminance * alpha + 255 * (255 - alpha);
        if (shadeOnPaper < 128 * 255) {
          block[8 + row * rowBytes + (column ~/ 8)] |= 0x80 >> (column % 8);
        }
      }
    }
    yield block;
  }
  yield Uint8List.fromList([0x1B, 0x64, 3]); // Feed for the tear bar.
}
