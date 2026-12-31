import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Busiest implements BaboonGeneratedLatest {
    private readonly _calls: bigint;
    private readonly _from: string;
    private readonly _seconds: number;

    constructor(calls: bigint, from_: string, seconds: number) {
        this._calls = calls
        this._from = from_
        this._seconds = seconds
    }

    public get calls(): bigint {
        return this._calls;
    }
    public get from_(): string {
        return this._from;
    }
    public get seconds(): number {
        return this._seconds;
    }

    public toJSON(): Record<string, unknown> {
        return {
            calls: this._calls,
            from: this._from,
            seconds: this._seconds
        };
    }

    public with(overrides: {calls?: bigint; from?: string; seconds?: number}): Busiest {
        return new Busiest(
            'calls' in overrides ? overrides.calls! : this._calls,
            'from' in overrides ? overrides.from! : this._from,
            'seconds' in overrides ? overrides.seconds! : this._seconds
        );
    }

    public static fromPlain(obj: {calls: bigint; from: string; seconds: number}): Busiest {
        return new Busiest(
            obj.calls,
            obj.from,
            obj.seconds
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Busiest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Busiest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Busiest'
    public baboonTypeIdentifier() {
        return Busiest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Busiest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Busiest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Busiest.BaboonMinReaderVersions
    }
    public static jsonCodec(): Busiest_JsonCodec {
        return Busiest_JsonCodec.instance
    }
    public static binCodec(): Busiest_UEBACodec {
        return Busiest_UEBACodec.instance
    }
}

export class Busiest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Busiest): unknown {
        if (this !== Busiest_JsonCodec.lazyInstance.value) {
          return Busiest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "calls": value.calls.toString(),
            "from": value.from_,
            "seconds": value.seconds,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Busiest {
        if (this !== Busiest_JsonCodec .lazyInstance.value) {
            return Busiest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Busiest (
            BaboonJsonDecode.i64(obj["calls"]),
            obj["from"] as string,
            BaboonJsonDecode.i32(obj["seconds"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Busiest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Busiest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Busiest'
    public baboonTypeIdentifier() {
        return Busiest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Busiest_JsonCodec())
    public static get instance(): Busiest_JsonCodec {
        return Busiest_JsonCodec.lazyInstance.value
    }
}

export class Busiest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Busiest, writer: BaboonBinWriter): void {
        if (this !== Busiest_UEBACodec.lazyInstance.value) {
            Busiest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.calls);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.from_);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.seconds);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.calls);
            BinTools.writeString(writer, value.from_);
            BinTools.writeI32(writer, value.seconds);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Busiest {
        if (this !== Busiest_UEBACodec .lazyInstance.value) {
            return Busiest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const calls = BinTools.readI64(reader);
        const from_ = BinTools.readString(reader);
        const seconds = BinTools.readI32(reader);
        return new Busiest(
            calls,
            from_,
            seconds,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Busiest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Busiest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Busiest'
    public baboonTypeIdentifier() {
        return Busiest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Busiest_UEBACodec())
    public static get instance(): Busiest_UEBACodec {
        return Busiest_UEBACodec.lazyInstance.value
    }
}