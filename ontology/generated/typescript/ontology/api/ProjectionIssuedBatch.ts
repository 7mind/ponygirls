import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ProjectionTarget, ProjectionTarget_JsonCodec, ProjectionTarget_UEBACodec} from './ProjectionTarget.js'

export class ProjectionIssuedBatch implements BaboonGeneratedLatest {
    private readonly _startIndex: number;
    private readonly _targets: Array<ProjectionTarget>;

    constructor(startIndex: number, targets: Array<ProjectionTarget>) {
        this._startIndex = startIndex
        this._targets = targets
    }

    public get startIndex(): number {
        return this._startIndex;
    }
    public get targets(): Array<ProjectionTarget> {
        return this._targets;
    }

    public toJSON(): Record<string, unknown> {
        return {
            startIndex: this._startIndex,
            targets: this._targets
        };
    }

    public with(overrides: {startIndex?: number; targets?: Array<ProjectionTarget>}): ProjectionIssuedBatch {
        return new ProjectionIssuedBatch(
            'startIndex' in overrides ? overrides.startIndex! : this._startIndex,
            'targets' in overrides ? overrides.targets! : this._targets
        );
    }

    public static fromPlain(obj: {startIndex: number; targets: Array<ProjectionTarget>}): ProjectionIssuedBatch {
        return new ProjectionIssuedBatch(
            obj.startIndex,
            obj.targets
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionIssuedBatch.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionIssuedBatch.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionIssuedBatch'
    public baboonTypeIdentifier() {
        return ProjectionIssuedBatch.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ProjectionIssuedBatch.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ProjectionIssuedBatch.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ProjectionIssuedBatch.BaboonMinReaderVersions
    }
    public static jsonCodec(): ProjectionIssuedBatch_JsonCodec {
        return ProjectionIssuedBatch_JsonCodec.instance
    }
    public static binCodec(): ProjectionIssuedBatch_UEBACodec {
        return ProjectionIssuedBatch_UEBACodec.instance
    }
}

export class ProjectionIssuedBatch_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionIssuedBatch): unknown {
        if (this !== ProjectionIssuedBatch_JsonCodec.lazyInstance.value) {
          return ProjectionIssuedBatch_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "startIndex": value.startIndex,
            "targets": Array.from(value.targets).map(item => ProjectionTarget_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ProjectionIssuedBatch {
        if (this !== ProjectionIssuedBatch_JsonCodec .lazyInstance.value) {
            return ProjectionIssuedBatch_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ProjectionIssuedBatch (
            BaboonJsonDecode.i32(obj["startIndex"]),
            (obj["targets"] as unknown[]).map(item => ProjectionTarget_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionIssuedBatch_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionIssuedBatch_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionIssuedBatch'
    public baboonTypeIdentifier() {
        return ProjectionIssuedBatch_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionIssuedBatch_JsonCodec())
    public static get instance(): ProjectionIssuedBatch_JsonCodec {
        return ProjectionIssuedBatch_JsonCodec.lazyInstance.value
    }
}

export class ProjectionIssuedBatch_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionIssuedBatch, writer: BaboonBinWriter): void {
        if (this !== ProjectionIssuedBatch_UEBACodec.lazyInstance.value) {
            ProjectionIssuedBatch_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.startIndex);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.targets).length);
            for (const item of value.targets) {
                ProjectionTarget_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, value.startIndex);
            BinTools.writeI32(writer, Array.from(value.targets).length);
            for (const item of value.targets) {
                ProjectionTarget_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ProjectionIssuedBatch {
        if (this !== ProjectionIssuedBatch_UEBACodec .lazyInstance.value) {
            return ProjectionIssuedBatch_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const startIndex = BinTools.readI32(reader);
        const targets = Array.from({ length: BinTools.readCount(reader) }, () => ProjectionTarget_UEBACodec.instance.decode(ctx, reader));
        return new ProjectionIssuedBatch(
            startIndex,
            targets,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionIssuedBatch_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionIssuedBatch_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionIssuedBatch'
    public baboonTypeIdentifier() {
        return ProjectionIssuedBatch_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionIssuedBatch_UEBACodec())
    public static get instance(): ProjectionIssuedBatch_UEBACodec {
        return ProjectionIssuedBatch_UEBACodec.lazyInstance.value
    }
}