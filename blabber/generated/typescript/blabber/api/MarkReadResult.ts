import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class MarkReadResult implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _readSeq: number;

    constructor(room: string, readSeq: number) {
        this._room = room
        this._readSeq = readSeq
    }

    public get room(): string {
        return this._room;
    }
    public get readSeq(): number {
        return this._readSeq;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            readSeq: this._readSeq
        };
    }

    public with(overrides: {room?: string; readSeq?: number}): MarkReadResult {
        return new MarkReadResult(
            'room' in overrides ? overrides.room! : this._room,
            'readSeq' in overrides ? overrides.readSeq! : this._readSeq
        );
    }

    public static fromPlain(obj: {room: string; readSeq: number}): MarkReadResult {
        return new MarkReadResult(
            obj.room,
            obj.readSeq
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return MarkReadResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return MarkReadResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#MarkReadResult'
    public baboonTypeIdentifier() {
        return MarkReadResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return MarkReadResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return MarkReadResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return MarkReadResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): MarkReadResult_JsonCodec {
        return MarkReadResult_JsonCodec.instance
    }
    public static binCodec(): MarkReadResult_UEBACodec {
        return MarkReadResult_UEBACodec.instance
    }
}

export class MarkReadResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MarkReadResult): unknown {
        if (this !== MarkReadResult_JsonCodec.lazyInstance.value) {
          return MarkReadResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "readSeq": value.readSeq,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MarkReadResult {
        if (this !== MarkReadResult_JsonCodec .lazyInstance.value) {
            return MarkReadResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MarkReadResult (
            obj["room"] as string,
            BaboonJsonDecode.i32(obj["readSeq"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return MarkReadResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return MarkReadResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#MarkReadResult'
    public baboonTypeIdentifier() {
        return MarkReadResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MarkReadResult_JsonCodec())
    public static get instance(): MarkReadResult_JsonCodec {
        return MarkReadResult_JsonCodec.lazyInstance.value
    }
}

export class MarkReadResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: MarkReadResult, writer: BaboonBinWriter): void {
        if (this !== MarkReadResult_UEBACodec.lazyInstance.value) {
            MarkReadResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.room);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.readSeq);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.room);
            BinTools.writeI32(writer, value.readSeq);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): MarkReadResult {
        if (this !== MarkReadResult_UEBACodec .lazyInstance.value) {
            return MarkReadResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const room = BinTools.readString(reader);
        const readSeq = BinTools.readI32(reader);
        return new MarkReadResult(
            room,
            readSeq,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return MarkReadResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return MarkReadResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#MarkReadResult'
    public baboonTypeIdentifier() {
        return MarkReadResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MarkReadResult_UEBACodec())
    public static get instance(): MarkReadResult_UEBACodec {
        return MarkReadResult_UEBACodec.lazyInstance.value
    }
}