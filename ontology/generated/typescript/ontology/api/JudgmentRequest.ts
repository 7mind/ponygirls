import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ReviewAction, ReviewAction_JsonCodec, ReviewAction_UEBACodec} from './ReviewAction.js'

export class JudgmentRequest implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _requestId: string;
    private readonly _presentationId: string;
    private readonly _action: ReviewAction;
    private readonly _rationale: string;

    constructor(scope: string, requestId: string, presentationId: string, action: ReviewAction, rationale: string) {
        this._scope = scope
        this._requestId = requestId
        this._presentationId = presentationId
        this._action = action
        this._rationale = rationale
    }

    public get scope(): string {
        return this._scope;
    }
    public get requestId(): string {
        return this._requestId;
    }
    public get presentationId(): string {
        return this._presentationId;
    }
    public get action(): ReviewAction {
        return this._action;
    }
    public get rationale(): string {
        return this._rationale;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            requestId: this._requestId,
            presentationId: this._presentationId,
            action: this._action,
            rationale: this._rationale
        };
    }

    public with(overrides: {scope?: string; requestId?: string; presentationId?: string; action?: ReviewAction; rationale?: string}): JudgmentRequest {
        return new JudgmentRequest(
            'scope' in overrides ? overrides.scope! : this._scope,
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'presentationId' in overrides ? overrides.presentationId! : this._presentationId,
            'action' in overrides ? overrides.action! : this._action,
            'rationale' in overrides ? overrides.rationale! : this._rationale
        );
    }

    public static fromPlain(obj: {scope: string; requestId: string; presentationId: string; action: ReviewAction; rationale: string}): JudgmentRequest {
        return new JudgmentRequest(
            obj.scope,
            obj.requestId,
            obj.presentationId,
            obj.action,
            obj.rationale
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return JudgmentRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return JudgmentRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#JudgmentRequest'
    public baboonTypeIdentifier() {
        return JudgmentRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return JudgmentRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return JudgmentRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return JudgmentRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): JudgmentRequest_JsonCodec {
        return JudgmentRequest_JsonCodec.instance
    }
    public static binCodec(): JudgmentRequest_UEBACodec {
        return JudgmentRequest_UEBACodec.instance
    }
}

export class JudgmentRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: JudgmentRequest): unknown {
        if (this !== JudgmentRequest_JsonCodec.lazyInstance.value) {
          return JudgmentRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "requestId": value.requestId,
            "presentationId": value.presentationId,
            "action": ReviewAction_JsonCodec.instance.encode(BaboonCodecContext.Default, value.action),
            "rationale": value.rationale,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): JudgmentRequest {
        if (this !== JudgmentRequest_JsonCodec .lazyInstance.value) {
            return JudgmentRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new JudgmentRequest (
            obj["scope"] as string,
            obj["requestId"] as string,
            obj["presentationId"] as string,
            ReviewAction_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["action"]),
            obj["rationale"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return JudgmentRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return JudgmentRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#JudgmentRequest'
    public baboonTypeIdentifier() {
        return JudgmentRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JudgmentRequest_JsonCodec())
    public static get instance(): JudgmentRequest_JsonCodec {
        return JudgmentRequest_JsonCodec.lazyInstance.value
    }
}

export class JudgmentRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: JudgmentRequest, writer: BaboonBinWriter): void {
        if (this !== JudgmentRequest_UEBACodec.lazyInstance.value) {
            JudgmentRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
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
                
                BinTools.writeUuid(buffer, value.presentationId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ReviewAction_UEBACodec.instance.encode(ctx, value.action, buffer);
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
                BinTools.writeString(buffer, value.rationale);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.scope);
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeUuid(writer, value.presentationId);
            ReviewAction_UEBACodec.instance.encode(ctx, value.action, writer);
            BinTools.writeString(writer, value.rationale);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): JudgmentRequest {
        if (this !== JudgmentRequest_UEBACodec .lazyInstance.value) {
            return JudgmentRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const requestId = BinTools.readUuid(reader);
        const presentationId = BinTools.readUuid(reader);
        const action = ReviewAction_UEBACodec.instance.decode(ctx, reader);
        const rationale = BinTools.readString(reader);
        return new JudgmentRequest(
            scope,
            requestId,
            presentationId,
            action,
            rationale,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return JudgmentRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return JudgmentRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#JudgmentRequest'
    public baboonTypeIdentifier() {
        return JudgmentRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JudgmentRequest_UEBACodec())
    public static get instance(): JudgmentRequest_UEBACodec {
        return JudgmentRequest_UEBACodec.lazyInstance.value
    }
}