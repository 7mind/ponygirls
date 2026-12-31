import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {CurationRecordPin, CurationRecordPin_JsonCodec, CurationRecordPin_UEBACodec} from './CurationRecordPin.js'
import {CurationSourcePin, CurationSourcePin_JsonCodec, CurationSourcePin_UEBACodec} from './CurationSourcePin.js'

export class CurationInputManifest implements BaboonGeneratedLatest {
    private readonly _attemptId: string;
    private readonly _seed: Array<CurationRecordPin>;
    private readonly _sources: Array<CurationSourcePin>;
    private readonly _encoding: string;
    private readonly _inputDigest: string;
    private readonly _inputBytes: bigint;
    private readonly _sealedAt: string;

    constructor(attemptId: string, seed: Array<CurationRecordPin>, sources: Array<CurationSourcePin>, encoding: string, inputDigest: string, inputBytes: bigint, sealedAt: string) {
        this._attemptId = attemptId
        this._seed = seed
        this._sources = sources
        this._encoding = encoding
        this._inputDigest = inputDigest
        this._inputBytes = inputBytes
        this._sealedAt = sealedAt
    }

    public get attemptId(): string {
        return this._attemptId;
    }
    public get seed(): Array<CurationRecordPin> {
        return this._seed;
    }
    public get sources(): Array<CurationSourcePin> {
        return this._sources;
    }
    public get encoding(): string {
        return this._encoding;
    }
    public get inputDigest(): string {
        return this._inputDigest;
    }
    public get inputBytes(): bigint {
        return this._inputBytes;
    }
    public get sealedAt(): string {
        return this._sealedAt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            attemptId: this._attemptId,
            seed: this._seed,
            sources: this._sources,
            encoding: this._encoding,
            inputDigest: this._inputDigest,
            inputBytes: this._inputBytes,
            sealedAt: this._sealedAt
        };
    }

    public with(overrides: {attemptId?: string; seed?: Array<CurationRecordPin>; sources?: Array<CurationSourcePin>; encoding?: string; inputDigest?: string; inputBytes?: bigint; sealedAt?: string}): CurationInputManifest {
        return new CurationInputManifest(
            'attemptId' in overrides ? overrides.attemptId! : this._attemptId,
            'seed' in overrides ? overrides.seed! : this._seed,
            'sources' in overrides ? overrides.sources! : this._sources,
            'encoding' in overrides ? overrides.encoding! : this._encoding,
            'inputDigest' in overrides ? overrides.inputDigest! : this._inputDigest,
            'inputBytes' in overrides ? overrides.inputBytes! : this._inputBytes,
            'sealedAt' in overrides ? overrides.sealedAt! : this._sealedAt
        );
    }

    public static fromPlain(obj: {attemptId: string; seed: Array<CurationRecordPin>; sources: Array<CurationSourcePin>; encoding: string; inputDigest: string; inputBytes: bigint; sealedAt: string}): CurationInputManifest {
        return new CurationInputManifest(
            obj.attemptId,
            obj.seed,
            obj.sources,
            obj.encoding,
            obj.inputDigest,
            obj.inputBytes,
            obj.sealedAt
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationInputManifest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationInputManifest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationInputManifest'
    public baboonTypeIdentifier() {
        return CurationInputManifest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CurationInputManifest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CurationInputManifest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CurationInputManifest.BaboonMinReaderVersions
    }
    public static jsonCodec(): CurationInputManifest_JsonCodec {
        return CurationInputManifest_JsonCodec.instance
    }
    public static binCodec(): CurationInputManifest_UEBACodec {
        return CurationInputManifest_UEBACodec.instance
    }
}

export class CurationInputManifest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationInputManifest): unknown {
        if (this !== CurationInputManifest_JsonCodec.lazyInstance.value) {
          return CurationInputManifest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "attemptId": value.attemptId,
            "seed": Array.from(value.seed).map(item => CurationRecordPin_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "sources": Array.from(value.sources).map(item => CurationSourcePin_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "encoding": value.encoding,
            "inputDigest": value.inputDigest,
            "inputBytes": value.inputBytes.toString(),
            "sealedAt": value.sealedAt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationInputManifest {
        if (this !== CurationInputManifest_JsonCodec .lazyInstance.value) {
            return CurationInputManifest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CurationInputManifest (
            obj["attemptId"] as string,
            (obj["seed"] as unknown[]).map(item => CurationRecordPin_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["sources"] as unknown[]).map(item => CurationSourcePin_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["encoding"] as string,
            obj["inputDigest"] as string,
            BaboonJsonDecode.i64(obj["inputBytes"]),
            obj["sealedAt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationInputManifest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationInputManifest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationInputManifest'
    public baboonTypeIdentifier() {
        return CurationInputManifest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationInputManifest_JsonCodec())
    public static get instance(): CurationInputManifest_JsonCodec {
        return CurationInputManifest_JsonCodec.lazyInstance.value
    }
}

export class CurationInputManifest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationInputManifest, writer: BaboonBinWriter): void {
        if (this !== CurationInputManifest_UEBACodec.lazyInstance.value) {
            CurationInputManifest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.attemptId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.seed).length);
            for (const item of value.seed) {
                CurationRecordPin_UEBACodec.instance.encode(ctx, item, buffer);
            }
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
                BinTools.writeI32(buffer, Array.from(value.sources).length);
            for (const item of value.sources) {
                CurationSourcePin_UEBACodec.instance.encode(ctx, item, buffer);
            }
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
                BinTools.writeString(buffer, value.encoding);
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
                BinTools.writeString(buffer, value.inputDigest);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.inputBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.sealedAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.attemptId);
            BinTools.writeI32(writer, Array.from(value.seed).length);
            for (const item of value.seed) {
                CurationRecordPin_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.sources).length);
            for (const item of value.sources) {
                CurationSourcePin_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeString(writer, value.encoding);
            BinTools.writeString(writer, value.inputDigest);
            BinTools.writeI64(writer, value.inputBytes);
            BinTools.writeString(writer, value.sealedAt);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationInputManifest {
        if (this !== CurationInputManifest_UEBACodec .lazyInstance.value) {
            return CurationInputManifest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const attemptId = BinTools.readUuid(reader);
        const seed = Array.from({ length: BinTools.readCount(reader) }, () => CurationRecordPin_UEBACodec.instance.decode(ctx, reader));
        const sources = Array.from({ length: BinTools.readCount(reader) }, () => CurationSourcePin_UEBACodec.instance.decode(ctx, reader));
        const encoding = BinTools.readString(reader);
        const inputDigest = BinTools.readString(reader);
        const inputBytes = BinTools.readI64(reader);
        const sealedAt = BinTools.readString(reader);
        return new CurationInputManifest(
            attemptId,
            seed,
            sources,
            encoding,
            inputDigest,
            inputBytes,
            sealedAt,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationInputManifest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationInputManifest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationInputManifest'
    public baboonTypeIdentifier() {
        return CurationInputManifest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationInputManifest_UEBACodec())
    public static get instance(): CurationInputManifest_UEBACodec {
        return CurationInputManifest_UEBACodec.lazyInstance.value
    }
}