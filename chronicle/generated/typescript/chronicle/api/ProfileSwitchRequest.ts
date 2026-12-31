import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ProfileSwitchRequest implements BaboonGeneratedLatest {
    private readonly _requestId: string;
    private readonly _targetProfile: string;
    private readonly _selectionHash: string;
    private readonly _confirm: boolean;

    constructor(requestId: string, targetProfile: string, selectionHash: string, confirm: boolean) {
        this._requestId = requestId
        this._targetProfile = targetProfile
        this._selectionHash = selectionHash
        this._confirm = confirm
    }

    public get requestId(): string {
        return this._requestId;
    }
    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get selectionHash(): string {
        return this._selectionHash;
    }
    public get confirm(): boolean {
        return this._confirm;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId,
            targetProfile: this._targetProfile,
            selectionHash: this._selectionHash,
            confirm: this._confirm
        };
    }

    public with(overrides: {requestId?: string; targetProfile?: string; selectionHash?: string; confirm?: boolean}): ProfileSwitchRequest {
        return new ProfileSwitchRequest(
            'requestId' in overrides ? overrides.requestId! : this._requestId,
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'selectionHash' in overrides ? overrides.selectionHash! : this._selectionHash,
            'confirm' in overrides ? overrides.confirm! : this._confirm
        );
    }

    public static fromPlain(obj: {requestId: string; targetProfile: string; selectionHash: string; confirm: boolean}): ProfileSwitchRequest {
        return new ProfileSwitchRequest(
            obj.requestId,
            obj.targetProfile,
            obj.selectionHash,
            obj.confirm
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ProfileSwitchRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ProfileSwitchRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ProfileSwitchRequest'
    public baboonTypeIdentifier() {
        return ProfileSwitchRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ProfileSwitchRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ProfileSwitchRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ProfileSwitchRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): ProfileSwitchRequest_JsonCodec {
        return ProfileSwitchRequest_JsonCodec.instance
    }
    public static binCodec(): ProfileSwitchRequest_UEBACodec {
        return ProfileSwitchRequest_UEBACodec.instance
    }
}

export class ProfileSwitchRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ProfileSwitchRequest): unknown {
        if (this !== ProfileSwitchRequest_JsonCodec.lazyInstance.value) {
          return ProfileSwitchRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
            "targetProfile": value.targetProfile,
            "selectionHash": value.selectionHash,
            "confirm": value.confirm,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ProfileSwitchRequest {
        if (this !== ProfileSwitchRequest_JsonCodec .lazyInstance.value) {
            return ProfileSwitchRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ProfileSwitchRequest (
            obj["requestId"] as string,
            obj["targetProfile"] as string,
            obj["selectionHash"] as string,
            obj["confirm"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ProfileSwitchRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ProfileSwitchRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ProfileSwitchRequest'
    public baboonTypeIdentifier() {
        return ProfileSwitchRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProfileSwitchRequest_JsonCodec())
    public static get instance(): ProfileSwitchRequest_JsonCodec {
        return ProfileSwitchRequest_JsonCodec.lazyInstance.value
    }
}

export class ProfileSwitchRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ProfileSwitchRequest, writer: BaboonBinWriter): void {
        if (this !== ProfileSwitchRequest_UEBACodec.lazyInstance.value) {
            ProfileSwitchRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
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
                BinTools.writeString(buffer, value.targetProfile);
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
                BinTools.writeString(buffer, value.selectionHash);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.confirm);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeString(writer, value.selectionHash);
            BinTools.writeBool(writer, value.confirm);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ProfileSwitchRequest {
        if (this !== ProfileSwitchRequest_UEBACodec .lazyInstance.value) {
            return ProfileSwitchRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        const targetProfile = BinTools.readString(reader);
        const selectionHash = BinTools.readString(reader);
        const confirm = BinTools.readBool(reader);
        return new ProfileSwitchRequest(
            requestId,
            targetProfile,
            selectionHash,
            confirm,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ProfileSwitchRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ProfileSwitchRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ProfileSwitchRequest'
    public baboonTypeIdentifier() {
        return ProfileSwitchRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ProfileSwitchRequest_UEBACodec())
    public static get instance(): ProfileSwitchRequest_UEBACodec {
        return ProfileSwitchRequest_UEBACodec.lazyInstance.value
    }
}