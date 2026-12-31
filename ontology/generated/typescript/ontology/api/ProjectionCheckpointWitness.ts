import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ProjectionCheckpoint, ProjectionCheckpoint_JsonCodec, ProjectionCheckpoint_UEBACodec} from './ProjectionCheckpoint.js'

export class ProjectionCheckpointWitness implements BaboonGeneratedLatest {
    private readonly _checkpoint: ProjectionCheckpoint;
    private readonly _sessionId: string;
    private readonly _requestId: string;

    constructor(checkpoint: ProjectionCheckpoint, sessionId: string, requestId: string) {
        this._checkpoint = checkpoint
        this._sessionId = sessionId
        this._requestId = requestId
    }

    public get checkpoint(): ProjectionCheckpoint {
        return this._checkpoint;
    }
    public get sessionId(): string {
        return this._sessionId;
    }
    public get requestId(): string {
        return this._requestId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            checkpoint: this._checkpoint,
            sessionId: this._sessionId,
            requestId: this._requestId
        };
    }

    public with(overrides: {checkpoint?: ProjectionCheckpoint; sessionId?: string; requestId?: string}): ProjectionCheckpointWitness {
        return new ProjectionCheckpointWitness(
            'checkpoint' in overrides ? overrides.checkpoint! : this._checkpoint,
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'requestId' in overrides ? overrides.requestId! : this._requestId
        );
    }

    public static fromPlain(obj: {checkpoint: ProjectionCheckpoint; sessionId: string; requestId: string}): ProjectionCheckpointWitness {
        return new ProjectionCheckpointWitness(
            obj.checkpoint,
            obj.sessionId,
            obj.requestId
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionCheckpointWitness.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionCheckpointWitness.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionCheckpointWitness'
    public baboonTypeIdentifier() {
        return ProjectionCheckpointWitness.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ProjectionCheckpointWitness.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ProjectionCheckpointWitness.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ProjectionCheckpointWitness.BaboonMinReaderVersions
    }
    public static jsonCodec(): ProjectionCheckpointWitness_JsonCodec {
        return ProjectionCheckpointWitness_JsonCodec.instance
    }
    public static binCodec(): ProjectionCheckpointWitness_UEBACodec {
        return ProjectionCheckpointWitness_UEBACodec.instance
    }
}

export class ProjectionCheckpointWitness_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionCheckpointWitness): unknown {
        if (this !== ProjectionCheckpointWitness_JsonCodec.lazyInstance.value) {
          return ProjectionCheckpointWitness_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "checkpoint": ProjectionCheckpoint_JsonCodec.instance.encode(BaboonCodecContext.Default, value.checkpoint),
            "sessionId": value.sessionId,
            "requestId": value.requestId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ProjectionCheckpointWitness {
        if (this !== ProjectionCheckpointWitness_JsonCodec .lazyInstance.value) {
            return ProjectionCheckpointWitness_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ProjectionCheckpointWitness (
            ProjectionCheckpoint_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["checkpoint"]),
            obj["sessionId"] as string,
            obj["requestId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionCheckpointWitness_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionCheckpointWitness_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionCheckpointWitness'
    public baboonTypeIdentifier() {
        return ProjectionCheckpointWitness_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionCheckpointWitness_JsonCodec())
    public static get instance(): ProjectionCheckpointWitness_JsonCodec {
        return ProjectionCheckpointWitness_JsonCodec.lazyInstance.value
    }
}

export class ProjectionCheckpointWitness_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionCheckpointWitness, writer: BaboonBinWriter): void {
        if (this !== ProjectionCheckpointWitness_UEBACodec.lazyInstance.value) {
            ProjectionCheckpointWitness_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ProjectionCheckpoint_UEBACodec.instance.encode(ctx, value.checkpoint, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ProjectionCheckpoint_UEBACodec.instance.encode(ctx, value.checkpoint, writer);
            BinTools.writeUuid(writer, value.sessionId);
            BinTools.writeUuid(writer, value.requestId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ProjectionCheckpointWitness {
        if (this !== ProjectionCheckpointWitness_UEBACodec .lazyInstance.value) {
            return ProjectionCheckpointWitness_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const checkpoint = ProjectionCheckpoint_UEBACodec.instance.decode(ctx, reader);
        const sessionId = BinTools.readUuid(reader);
        const requestId = BinTools.readUuid(reader);
        return new ProjectionCheckpointWitness(
            checkpoint,
            sessionId,
            requestId,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionCheckpointWitness_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionCheckpointWitness_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionCheckpointWitness'
    public baboonTypeIdentifier() {
        return ProjectionCheckpointWitness_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionCheckpointWitness_UEBACodec())
    public static get instance(): ProjectionCheckpointWitness_UEBACodec {
        return ProjectionCheckpointWitness_UEBACodec.lazyInstance.value
    }
}