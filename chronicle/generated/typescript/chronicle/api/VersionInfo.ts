import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class VersionInfo implements BaboonGeneratedLatest {
    private readonly _current: string;
    private readonly _minimum: string;
    private readonly _supported: Array<string>;

    constructor(current: string, minimum: string, supported: Array<string>) {
        this._current = current
        this._minimum = minimum
        this._supported = supported
    }

    public get current(): string {
        return this._current;
    }
    public get minimum(): string {
        return this._minimum;
    }
    public get supported(): Array<string> {
        return this._supported;
    }

    public toJSON(): Record<string, unknown> {
        return {
            current: this._current,
            minimum: this._minimum,
            supported: this._supported
        };
    }

    public with(overrides: {current?: string; minimum?: string; supported?: Array<string>}): VersionInfo {
        return new VersionInfo(
            'current' in overrides ? overrides.current! : this._current,
            'minimum' in overrides ? overrides.minimum! : this._minimum,
            'supported' in overrides ? overrides.supported! : this._supported
        );
    }

    public static fromPlain(obj: {current: string; minimum: string; supported: Array<string>}): VersionInfo {
        return new VersionInfo(
            obj.current,
            obj.minimum,
            obj.supported
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return VersionInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return VersionInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#VersionInfo'
    public baboonTypeIdentifier() {
        return VersionInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return VersionInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return VersionInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return VersionInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): VersionInfo_JsonCodec {
        return VersionInfo_JsonCodec.instance
    }
    public static binCodec(): VersionInfo_UEBACodec {
        return VersionInfo_UEBACodec.instance
    }
}

export class VersionInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: VersionInfo): unknown {
        if (this !== VersionInfo_JsonCodec.lazyInstance.value) {
          return VersionInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "current": value.current,
            "minimum": value.minimum,
            "supported": Array.from(value.supported),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): VersionInfo {
        if (this !== VersionInfo_JsonCodec .lazyInstance.value) {
            return VersionInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new VersionInfo (
            obj["current"] as string,
            obj["minimum"] as string,
            (obj["supported"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return VersionInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return VersionInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#VersionInfo'
    public baboonTypeIdentifier() {
        return VersionInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new VersionInfo_JsonCodec())
    public static get instance(): VersionInfo_JsonCodec {
        return VersionInfo_JsonCodec.lazyInstance.value
    }
}

export class VersionInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: VersionInfo, writer: BaboonBinWriter): void {
        if (this !== VersionInfo_UEBACodec.lazyInstance.value) {
            VersionInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.current);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.minimum);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.supported).length);
            for (const item of value.supported) {
                BinTools.writeString(buffer, item);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.current);
            BinTools.writeString(writer, value.minimum);
            BinTools.writeI32(writer, Array.from(value.supported).length);
            for (const item of value.supported) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): VersionInfo {
        if (this !== VersionInfo_UEBACodec .lazyInstance.value) {
            return VersionInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const current = BinTools.readString(reader);
        const minimum = BinTools.readString(reader);
        const supported = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new VersionInfo(
            current,
            minimum,
            supported,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return VersionInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return VersionInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#VersionInfo'
    public baboonTypeIdentifier() {
        return VersionInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new VersionInfo_UEBACodec())
    public static get instance(): VersionInfo_UEBACodec {
        return VersionInfo_UEBACodec.lazyInstance.value
    }
}