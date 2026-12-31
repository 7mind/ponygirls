import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ProjectionCheckpoint, ProjectionCheckpoint_JsonCodec, ProjectionCheckpoint_UEBACodec} from './ProjectionCheckpoint.js'
import {ProjectionTarget, ProjectionTarget_JsonCodec, ProjectionTarget_UEBACodec} from './ProjectionTarget.js'

export class ProjectionAckInput implements BaboonGeneratedLatest {
    private readonly _sessionId: string;
    private readonly _requestId: string;
    private readonly _target: ProjectionTarget;
    private readonly _observed: ProjectionCheckpoint;

    constructor(sessionId: string, requestId: string, target: ProjectionTarget, observed: ProjectionCheckpoint) {
        this._sessionId = sessionId
        this._requestId = requestId
        this._target = target
        this._observed = observed
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get requestId(): string {
        return this._requestId;
    }
    public get target(): ProjectionTarget {
        return this._target;
    }
    public get observed(): ProjectionCheckpoint {
        return this._observed;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            requestId: this._requestId,
            target: this._target,
            observed: this._observed
        };
    }

    public with(overrides: {sessionId?: string; requestId?: string; target?: ProjectionTarget; observed?: ProjectionCheckpoint}): ProjectionAckInput {
        return new ProjectionAckInput(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'target' in overrides ? overrides.target! : this._target,
            'observed' in overrides ? overrides.observed! : this._observed
        );
    }

    public static fromPlain(obj: {sessionId: string; requestId: string; target: ProjectionTarget; observed: ProjectionCheckpoint}): ProjectionAckInput {
        return new ProjectionAckInput(
            obj.sessionId,
            obj.requestId,
            obj.target,
            obj.observed
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionAckInput.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionAckInput.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionAckInput'
    public baboonTypeIdentifier() {
        return ProjectionAckInput.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ProjectionAckInput.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ProjectionAckInput.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ProjectionAckInput.BaboonMinReaderVersions
    }
    public static jsonCodec(): ProjectionAckInput_JsonCodec {
        return ProjectionAckInput_JsonCodec.instance
    }
    public static binCodec(): ProjectionAckInput_UEBACodec {
        return ProjectionAckInput_UEBACodec.instance
    }
}

export class ProjectionAckInput_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionAckInput): unknown {
        if (this !== ProjectionAckInput_JsonCodec.lazyInstance.value) {
          return ProjectionAckInput_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "requestId": value.requestId,
            "target": ProjectionTarget_JsonCodec.instance.encode(BaboonCodecContext.Default, value.target),
            "observed": ProjectionCheckpoint_JsonCodec.instance.encode(BaboonCodecContext.Default, value.observed),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ProjectionAckInput {
        if (this !== ProjectionAckInput_JsonCodec .lazyInstance.value) {
            return ProjectionAckInput_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ProjectionAckInput (
            obj["sessionId"] as string,
            obj["requestId"] as string,
            ProjectionTarget_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["target"]),
            ProjectionCheckpoint_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["observed"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionAckInput_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionAckInput_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionAckInput'
    public baboonTypeIdentifier() {
        return ProjectionAckInput_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionAckInput_JsonCodec())
    public static get instance(): ProjectionAckInput_JsonCodec {
        return ProjectionAckInput_JsonCodec.lazyInstance.value
    }
}

export class ProjectionAckInput_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ProjectionAckInput, writer: BaboonBinWriter): void {
        if (this !== ProjectionAckInput_UEBACodec.lazyInstance.value) {
            ProjectionAckInput_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ProjectionTarget_UEBACodec.instance.encode(ctx, value.target, buffer);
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
                ProjectionCheckpoint_UEBACodec.instance.encode(ctx, value.observed, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            BinTools.writeUuid(writer, value.requestId);
            ProjectionTarget_UEBACodec.instance.encode(ctx, value.target, writer);
            ProjectionCheckpoint_UEBACodec.instance.encode(ctx, value.observed, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ProjectionAckInput {
        if (this !== ProjectionAckInput_UEBACodec .lazyInstance.value) {
            return ProjectionAckInput_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const requestId = BinTools.readUuid(reader);
        const target = ProjectionTarget_UEBACodec.instance.decode(ctx, reader);
        const observed = ProjectionCheckpoint_UEBACodec.instance.decode(ctx, reader);
        return new ProjectionAckInput(
            sessionId,
            requestId,
            target,
            observed,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ProjectionAckInput_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ProjectionAckInput_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ProjectionAckInput'
    public baboonTypeIdentifier() {
        return ProjectionAckInput_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProjectionAckInput_UEBACodec())
    public static get instance(): ProjectionAckInput_UEBACodec {
        return ProjectionAckInput_UEBACodec.lazyInstance.value
    }
}