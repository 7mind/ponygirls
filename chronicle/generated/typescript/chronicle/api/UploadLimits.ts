import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class UploadLimits implements BaboonGeneratedLatest {
    private readonly _maxPartBytes: bigint;
    private readonly _maxLargePartBytes: bigint;
    private readonly _maxRecordBytes: bigint;
    private readonly _maxRawBytes: bigint;
    private readonly _maxMessages: number;

    constructor(maxPartBytes: bigint, maxLargePartBytes: bigint, maxRecordBytes: bigint, maxRawBytes: bigint, maxMessages: number) {
        this._maxPartBytes = maxPartBytes
        this._maxLargePartBytes = maxLargePartBytes
        this._maxRecordBytes = maxRecordBytes
        this._maxRawBytes = maxRawBytes
        this._maxMessages = maxMessages
    }

    public get maxPartBytes(): bigint {
        return this._maxPartBytes;
    }
    public get maxLargePartBytes(): bigint {
        return this._maxLargePartBytes;
    }
    public get maxRecordBytes(): bigint {
        return this._maxRecordBytes;
    }
    public get maxRawBytes(): bigint {
        return this._maxRawBytes;
    }
    public get maxMessages(): number {
        return this._maxMessages;
    }

    public toJSON(): Record<string, unknown> {
        return {
            maxPartBytes: this._maxPartBytes,
            maxLargePartBytes: this._maxLargePartBytes,
            maxRecordBytes: this._maxRecordBytes,
            maxRawBytes: this._maxRawBytes,
            maxMessages: this._maxMessages
        };
    }

    public with(overrides: {maxPartBytes?: bigint; maxLargePartBytes?: bigint; maxRecordBytes?: bigint; maxRawBytes?: bigint; maxMessages?: number}): UploadLimits {
        return new UploadLimits(
            'maxPartBytes' in overrides ? overrides.maxPartBytes! : this._maxPartBytes,
            'maxLargePartBytes' in overrides ? overrides.maxLargePartBytes! : this._maxLargePartBytes,
            'maxRecordBytes' in overrides ? overrides.maxRecordBytes! : this._maxRecordBytes,
            'maxRawBytes' in overrides ? overrides.maxRawBytes! : this._maxRawBytes,
            'maxMessages' in overrides ? overrides.maxMessages! : this._maxMessages
        );
    }

    public static fromPlain(obj: {maxPartBytes: bigint; maxLargePartBytes: bigint; maxRecordBytes: bigint; maxRawBytes: bigint; maxMessages: number}): UploadLimits {
        return new UploadLimits(
            obj.maxPartBytes,
            obj.maxLargePartBytes,
            obj.maxRecordBytes,
            obj.maxRawBytes,
            obj.maxMessages
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadLimits.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadLimits.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadLimits'
    public baboonTypeIdentifier() {
        return UploadLimits.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return UploadLimits.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return UploadLimits.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return UploadLimits.BaboonMinReaderVersions
    }
    public static jsonCodec(): UploadLimits_JsonCodec {
        return UploadLimits_JsonCodec.instance
    }
    public static binCodec(): UploadLimits_UEBACodec {
        return UploadLimits_UEBACodec.instance
    }
}

export class UploadLimits_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: UploadLimits): unknown {
        if (this !== UploadLimits_JsonCodec.lazyInstance.value) {
          return UploadLimits_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "maxPartBytes": value.maxPartBytes.toString(),
            "maxLargePartBytes": value.maxLargePartBytes.toString(),
            "maxRecordBytes": value.maxRecordBytes.toString(),
            "maxRawBytes": value.maxRawBytes.toString(),
            "maxMessages": value.maxMessages,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): UploadLimits {
        if (this !== UploadLimits_JsonCodec .lazyInstance.value) {
            return UploadLimits_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new UploadLimits (
            BaboonJsonDecode.i64(obj["maxPartBytes"]),
            BaboonJsonDecode.i64(obj["maxLargePartBytes"]),
            BaboonJsonDecode.i64(obj["maxRecordBytes"]),
            BaboonJsonDecode.i64(obj["maxRawBytes"]),
            BaboonJsonDecode.i32(obj["maxMessages"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadLimits_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadLimits_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadLimits'
    public baboonTypeIdentifier() {
        return UploadLimits_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UploadLimits_JsonCodec())
    public static get instance(): UploadLimits_JsonCodec {
        return UploadLimits_JsonCodec.lazyInstance.value
    }
}

export class UploadLimits_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: UploadLimits, writer: BaboonBinWriter): void {
        if (this !== UploadLimits_UEBACodec.lazyInstance.value) {
            UploadLimits_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.maxPartBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.maxLargePartBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.maxRecordBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.maxRawBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.maxMessages);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.maxPartBytes);
            BinTools.writeI64(writer, value.maxLargePartBytes);
            BinTools.writeI64(writer, value.maxRecordBytes);
            BinTools.writeI64(writer, value.maxRawBytes);
            BinTools.writeI32(writer, value.maxMessages);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): UploadLimits {
        if (this !== UploadLimits_UEBACodec .lazyInstance.value) {
            return UploadLimits_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const maxPartBytes = BinTools.readI64(reader);
        const maxLargePartBytes = BinTools.readI64(reader);
        const maxRecordBytes = BinTools.readI64(reader);
        const maxRawBytes = BinTools.readI64(reader);
        const maxMessages = BinTools.readI32(reader);
        return new UploadLimits(
            maxPartBytes,
            maxLargePartBytes,
            maxRecordBytes,
            maxRawBytes,
            maxMessages,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadLimits_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadLimits_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadLimits'
    public baboonTypeIdentifier() {
        return UploadLimits_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UploadLimits_UEBACodec())
    public static get instance(): UploadLimits_UEBACodec {
        return UploadLimits_UEBACodec.lazyInstance.value
    }
}