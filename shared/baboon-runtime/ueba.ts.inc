
// One compact Baboon value per already size-bounded transport frame.
export const UEBA_MEDIA_TYPE = 'application/x-baboon-ueba';

export function encodeUeba<T>(codec: BaboonBinCodec<T>, value: T): Uint8Array<ArrayBuffer> {
    const writer = new BaboonBinWriter();
    codec.encode(BaboonCodecContext.Compact, value, writer);
    return writer.toBytes() as Uint8Array<ArrayBuffer>;
}

export function decodeUeba<T>(codec: BaboonBinCodec<T>, bytes: Uint8Array): T {
    const reader = new BaboonBinReader(bytes);
    const result = codec.decode(BaboonCodecContext.Compact, reader);
    if (reader.remaining() !== 0) throw new BaboonDecoderFailure('trailing UEBA bytes');
    return result;
}
