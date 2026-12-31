import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Details, Details_JsonCodec, Details_UEBACodec} from './Details.js'

export class Manifest implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _model: string;
    private readonly _revision: string;
    private readonly _dimensions: number;
    private readonly _normalization: string;
    private readonly _queryPrefix: string;
    private readonly _documentPrefix: string;
    private readonly _details: Details | undefined;

    constructor(id: string, model: string, revision: string, dimensions: number, normalization: string, queryPrefix: string, documentPrefix: string, details: Details | undefined) {
        this._id = id
        this._model = model
        this._revision = revision
        this._dimensions = dimensions
        this._normalization = normalization
        this._queryPrefix = queryPrefix
        this._documentPrefix = documentPrefix
        this._details = details
    }

    public get id(): string {
        return this._id;
    }
    public get model(): string {
        return this._model;
    }
    public get revision(): string {
        return this._revision;
    }
    public get dimensions(): number {
        return this._dimensions;
    }
    public get normalization(): string {
        return this._normalization;
    }
    public get queryPrefix(): string {
        return this._queryPrefix;
    }
    public get documentPrefix(): string {
        return this._documentPrefix;
    }
    public get details(): Details | undefined {
        return this._details;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            model: this._model,
            revision: this._revision,
            dimensions: this._dimensions,
            normalization: this._normalization,
            queryPrefix: this._queryPrefix,
            documentPrefix: this._documentPrefix,
            details: this._details !== undefined ? this._details : undefined
        };
    }

    public with(overrides: {id?: string; model?: string; revision?: string; dimensions?: number; normalization?: string; queryPrefix?: string; documentPrefix?: string; details?: Details | undefined}): Manifest {
        return new Manifest(
            'id' in overrides ? overrides.id! : this._id,
            'model' in overrides ? overrides.model! : this._model,
            'revision' in overrides ? overrides.revision! : this._revision,
            'dimensions' in overrides ? overrides.dimensions! : this._dimensions,
            'normalization' in overrides ? overrides.normalization! : this._normalization,
            'queryPrefix' in overrides ? overrides.queryPrefix! : this._queryPrefix,
            'documentPrefix' in overrides ? overrides.documentPrefix! : this._documentPrefix,
            'details' in overrides ? overrides.details! : this._details
        );
    }

    public static fromPlain(obj: {id: string; model: string; revision: string; dimensions: number; normalization: string; queryPrefix: string; documentPrefix: string; details: Details | undefined}): Manifest {
        return new Manifest(
            obj.id,
            obj.model,
            obj.revision,
            obj.dimensions,
            obj.normalization,
            obj.queryPrefix,
            obj.documentPrefix,
            obj.details
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Manifest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Manifest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Manifest'
    public baboonTypeIdentifier() {
        return Manifest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Manifest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Manifest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Manifest.BaboonMinReaderVersions
    }
    public static jsonCodec(): Manifest_JsonCodec {
        return Manifest_JsonCodec.instance
    }
    public static binCodec(): Manifest_UEBACodec {
        return Manifest_UEBACodec.instance
    }
}

export class Manifest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Manifest): unknown {
        if (this !== Manifest_JsonCodec.lazyInstance.value) {
          return Manifest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "model": value.model,
            "revision": value.revision,
            "dimensions": value.dimensions,
            "normalization": value.normalization,
            "queryPrefix": value.queryPrefix,
            "documentPrefix": value.documentPrefix,
            "details": value.details === undefined ? null : Details_JsonCodec.instance.encode(BaboonCodecContext.Default, value.details),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Manifest {
        if (this !== Manifest_JsonCodec .lazyInstance.value) {
            return Manifest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Manifest (
            obj["id"] as string,
            obj["model"] as string,
            obj["revision"] as string,
            BaboonJsonDecode.i32(obj["dimensions"]),
            obj["normalization"] as string,
            obj["queryPrefix"] as string,
            obj["documentPrefix"] as string,
            obj["details"] === undefined || obj["details"] === null ? undefined : obj["details"] === undefined || obj["details"] === null ? undefined : Details_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["details"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Manifest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Manifest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Manifest'
    public baboonTypeIdentifier() {
        return Manifest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Manifest_JsonCodec())
    public static get instance(): Manifest_JsonCodec {
        return Manifest_JsonCodec.lazyInstance.value
    }
}

export class Manifest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Manifest, writer: BaboonBinWriter): void {
        if (this !== Manifest_UEBACodec.lazyInstance.value) {
            Manifest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.id);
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
                BinTools.writeString(buffer, value.model);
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
                BinTools.writeString(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.dimensions);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.normalization);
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
                BinTools.writeString(buffer, value.queryPrefix);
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
                BinTools.writeString(buffer, value.documentPrefix);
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
                if (value.details === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Details_UEBACodec.instance.encode(ctx, value.details, buffer);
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
            BinTools.writeString(writer, value.id);
            BinTools.writeString(writer, value.model);
            BinTools.writeString(writer, value.revision);
            BinTools.writeI32(writer, value.dimensions);
            BinTools.writeString(writer, value.normalization);
            BinTools.writeString(writer, value.queryPrefix);
            BinTools.writeString(writer, value.documentPrefix);
            if (value.details === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Details_UEBACodec.instance.encode(ctx, value.details, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Manifest {
        if (this !== Manifest_UEBACodec .lazyInstance.value) {
            return Manifest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 7);
        if (ctx.useIndices && indexCount !== 7) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const model = BinTools.readString(reader);
        const revision = BinTools.readString(reader);
        const dimensions = BinTools.readI32(reader);
        const normalization = BinTools.readString(reader);
        const queryPrefix = BinTools.readString(reader);
        const documentPrefix = BinTools.readString(reader);
        const details = (!BinTools.readBool(reader) ? undefined : Details_UEBACodec.instance.decode(ctx, reader));
        return new Manifest(
            id,
            model,
            revision,
            dimensions,
            normalization,
            queryPrefix,
            documentPrefix,
            details,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Manifest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Manifest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Manifest'
    public baboonTypeIdentifier() {
        return Manifest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Manifest_UEBACodec())
    public static get instance(): Manifest_UEBACodec {
        return Manifest_UEBACodec.lazyInstance.value
    }
}