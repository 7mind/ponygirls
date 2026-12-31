import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ProjectionIssuedBatch, ProjectionIssuedBatch_JsonCodec, ProjectionIssuedBatch_UEBACodec} from './ProjectionIssuedBatch.js'

export class ProjectionProgress implements BaboonGeneratedLatest {
    private readonly _issuedThrough: number;
    private readonly _batch: ProjectionIssuedBatch | undefined;

    constructor(issuedThrough: number, batch: ProjectionIssuedBatch | undefined) {
        this._issuedThrough = issuedThrough
        this._batch = batch
    }

    public get issuedThrough(): number {
        return this._issuedThrough;
    }
    public get batch(): ProjectionIssuedBatch | undefined {
        return this._batch;
    }

    public toJSON(): Record<string, unknown> {
        return {
            issuedThrough: this._issuedThrough,
            batch: this._batch !== undefined ? this._batch : undefined
        };
    }

    public with(overrides: {issuedThrough?: number; batch?: ProjectionIssuedBatch | undefined}): ProjectionProgress {
        return new ProjectionProgress(
            'issuedThrough' in overrides ? overrides.issuedThrough! : this._issuedThrough,
            'batch' in overrides ? overrides.batch! : this._batch
        );
    }

    public static fromPlain(obj: {issuedThrough: number; batch: ProjectionIssuedBatch | undefined}): ProjectionProgress {
        return new ProjectionProgress(
            obj.issuedThrough,
            obj.batch
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionProgress.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionProgress.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionProgress'
    public baboonTypeIdentifier() {
        return ProjectionProgress.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ProjectionProgress.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ProjectionProgress.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ProjectionProgress.BaboonMinReaderVersions
    }
    public static jsonCodec(): ProjectionProgress_JsonCodec {
        return ProjectionProgress_JsonCodec.instance
    }
    public static binCodec(): ProjectionProgress_UEBACodec {
        return ProjectionProgress_UEBACodec.instance
    }
}

export class ProjectionProgress_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionProgress): unknown {
        if (this !== ProjectionProgress_JsonCodec.lazyInstance.value) {
          return ProjectionProgress_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "issuedThrough": value.issuedThrough,
            "batch": value.batch === undefined ? null : ProjectionIssuedBatch_JsonCodec.instance.encode(BaboonCodecContext.Default, value.batch),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ProjectionProgress {
        if (this !== ProjectionProgress_JsonCodec .lazyInstance.value) {
            return ProjectionProgress_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ProjectionProgress (
            BaboonJsonDecode.i32(obj["issuedThrough"]),
            obj["batch"] === undefined || obj["batch"] === null ? undefined : obj["batch"] === undefined || obj["batch"] === null ? undefined : ProjectionIssuedBatch_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["batch"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionProgress_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionProgress_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionProgress'
    public baboonTypeIdentifier() {
        return ProjectionProgress_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionProgress_JsonCodec())
    public static get instance(): ProjectionProgress_JsonCodec {
        return ProjectionProgress_JsonCodec.lazyInstance.value
    }
}

export class ProjectionProgress_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionProgress, writer: BaboonBinWriter): void {
        if (this !== ProjectionProgress_UEBACodec.lazyInstance.value) {
            ProjectionProgress_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.issuedThrough);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.batch === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ProjectionIssuedBatch_UEBACodec.instance.encode(ctx, value.batch, buffer);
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
            BinTools.writeI32(writer, value.issuedThrough);
            if (value.batch === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ProjectionIssuedBatch_UEBACodec.instance.encode(ctx, value.batch, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ProjectionProgress {
        if (this !== ProjectionProgress_UEBACodec .lazyInstance.value) {
            return ProjectionProgress_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const issuedThrough = BinTools.readI32(reader);
        const batch = (!BinTools.readBool(reader) ? undefined : ProjectionIssuedBatch_UEBACodec.instance.decode(ctx, reader));
        return new ProjectionProgress(
            issuedThrough,
            batch,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionProgress_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionProgress_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionProgress'
    public baboonTypeIdentifier() {
        return ProjectionProgress_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionProgress_UEBACodec())
    public static get instance(): ProjectionProgress_UEBACodec {
        return ProjectionProgress_UEBACodec.lazyInstance.value
    }
}