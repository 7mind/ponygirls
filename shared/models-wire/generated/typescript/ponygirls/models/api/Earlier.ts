import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Manifest, Manifest_JsonCodec, Manifest_UEBACodec} from './Manifest.js'

export class Earlier implements BaboonGeneratedLatest {
    private readonly _manifest: Manifest;
    private readonly _source: string;
    private readonly _from: string;
    private readonly _until: string;
    private readonly _embedded: bigint | undefined;
    private readonly _at: string | undefined;

    constructor(manifest: Manifest, source: string, from_: string, until: string, embedded: bigint | undefined, at: string | undefined) {
        this._manifest = manifest
        this._source = source
        this._from = from_
        this._until = until
        this._embedded = embedded
        this._at = at
    }

    public get manifest(): Manifest {
        return this._manifest;
    }
    public get source(): string {
        return this._source;
    }
    public get from_(): string {
        return this._from;
    }
    public get until(): string {
        return this._until;
    }
    public get embedded(): bigint | undefined {
        return this._embedded;
    }
    public get at(): string | undefined {
        return this._at;
    }

    public toJSON(): Record<string, unknown> {
        return {
            manifest: this._manifest,
            source: this._source,
            from: this._from,
            until: this._until,
            embedded: this._embedded !== undefined ? this._embedded : undefined,
            at: this._at !== undefined ? this._at : undefined
        };
    }

    public with(overrides: {manifest?: Manifest; source?: string; from?: string; until?: string; embedded?: bigint | undefined; at?: string | undefined}): Earlier {
        return new Earlier(
            'manifest' in overrides ? overrides.manifest! : this._manifest,
            'source' in overrides ? overrides.source! : this._source,
            'from' in overrides ? overrides.from! : this._from,
            'until' in overrides ? overrides.until! : this._until,
            'embedded' in overrides ? overrides.embedded! : this._embedded,
            'at' in overrides ? overrides.at! : this._at
        );
    }

    public static fromPlain(obj: {manifest: Manifest; source: string; from: string; until: string; embedded: bigint | undefined; at: string | undefined}): Earlier {
        return new Earlier(
            obj.manifest,
            obj.source,
            obj.from,
            obj.until,
            obj.embedded,
            obj.at
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Earlier.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Earlier.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Earlier'
    public baboonTypeIdentifier() {
        return Earlier.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Earlier.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Earlier.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Earlier.BaboonMinReaderVersions
    }
    public static jsonCodec(): Earlier_JsonCodec {
        return Earlier_JsonCodec.instance
    }
    public static binCodec(): Earlier_UEBACodec {
        return Earlier_UEBACodec.instance
    }
}

export class Earlier_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Earlier): unknown {
        if (this !== Earlier_JsonCodec.lazyInstance.value) {
          return Earlier_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "manifest": Manifest_JsonCodec.instance.encode(BaboonCodecContext.Default, value.manifest),
            "source": value.source,
            "from": value.from_,
            "until": value.until,
            "embedded": value.embedded === undefined ? null : value.embedded.toString(),
            "at": value.at === undefined ? null : value.at,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Earlier {
        if (this !== Earlier_JsonCodec .lazyInstance.value) {
            return Earlier_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Earlier (
            Manifest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["manifest"]),
            obj["source"] as string,
            obj["from"] as string,
            obj["until"] as string,
            obj["embedded"] === undefined || obj["embedded"] === null ? undefined : obj["embedded"] === undefined || obj["embedded"] === null ? undefined : BaboonJsonDecode.i64(obj["embedded"]),
            obj["at"] === undefined || obj["at"] === null ? undefined : obj["at"] === undefined || obj["at"] === null ? undefined : obj["at"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Earlier_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Earlier_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Earlier'
    public baboonTypeIdentifier() {
        return Earlier_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Earlier_JsonCodec())
    public static get instance(): Earlier_JsonCodec {
        return Earlier_JsonCodec.lazyInstance.value
    }
}

export class Earlier_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Earlier, writer: BaboonBinWriter): void {
        if (this !== Earlier_UEBACodec.lazyInstance.value) {
            Earlier_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Manifest_UEBACodec.instance.encode(ctx, value.manifest, buffer);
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
                BinTools.writeString(buffer, value.source);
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
                BinTools.writeString(buffer, value.from_);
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
                BinTools.writeString(buffer, value.until);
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
                if (value.embedded === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.embedded);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.at === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.at);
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
            Manifest_UEBACodec.instance.encode(ctx, value.manifest, writer);
            BinTools.writeString(writer, value.source);
            BinTools.writeString(writer, value.from_);
            BinTools.writeString(writer, value.until);
            if (value.embedded === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.embedded);
            }
            if (value.at === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.at);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Earlier {
        if (this !== Earlier_UEBACodec .lazyInstance.value) {
            return Earlier_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const manifest = Manifest_UEBACodec.instance.decode(ctx, reader);
        const source = BinTools.readString(reader);
        const from_ = BinTools.readString(reader);
        const until = BinTools.readString(reader);
        const embedded = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const at = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Earlier(
            manifest,
            source,
            from_,
            until,
            embedded,
            at,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Earlier_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Earlier_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Earlier'
    public baboonTypeIdentifier() {
        return Earlier_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Earlier_UEBACodec())
    public static get instance(): Earlier_UEBACodec {
        return Earlier_UEBACodec.lazyInstance.value
    }
}