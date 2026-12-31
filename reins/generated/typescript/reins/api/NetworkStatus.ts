import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {NetworkFailure, NetworkFailure_JsonCodec, NetworkFailure_UEBACodec} from './NetworkFailure.js'
import {NetworkState, NetworkState_JsonCodec, NetworkState_UEBACodec} from './NetworkState.js'

export class NetworkStatus implements BaboonGeneratedLatest {
    private readonly _state: NetworkState;
    private readonly _url: string;
    private readonly _failure: NetworkFailure | undefined;
    private readonly _detail: string | undefined;

    constructor(state: NetworkState, url: string, failure: NetworkFailure | undefined, detail: string | undefined) {
        this._state = state
        this._url = url
        this._failure = failure
        this._detail = detail
    }

    public get state(): NetworkState {
        return this._state;
    }
    public get url(): string {
        return this._url;
    }
    public get failure(): NetworkFailure | undefined {
        return this._failure;
    }
    public get detail(): string | undefined {
        return this._detail;
    }

    public toJSON(): Record<string, unknown> {
        return {
            state: this._state,
            url: this._url,
            failure: this._failure !== undefined ? this._failure : undefined,
            detail: this._detail !== undefined ? this._detail : undefined
        };
    }

    public with(overrides: {state?: NetworkState; url?: string; failure?: NetworkFailure | undefined; detail?: string | undefined}): NetworkStatus {
        return new NetworkStatus(
            'state' in overrides ? overrides.state! : this._state,
            'url' in overrides ? overrides.url! : this._url,
            'failure' in overrides ? overrides.failure! : this._failure,
            'detail' in overrides ? overrides.detail! : this._detail
        );
    }

    public static fromPlain(obj: {state: NetworkState; url: string; failure: NetworkFailure | undefined; detail: string | undefined}): NetworkStatus {
        return new NetworkStatus(
            obj.state,
            obj.url,
            obj.failure,
            obj.detail
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkStatus.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkStatus.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkStatus'
    public baboonTypeIdentifier() {
        return NetworkStatus.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return NetworkStatus.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return NetworkStatus.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return NetworkStatus.BaboonMinReaderVersions
    }
    public static jsonCodec(): NetworkStatus_JsonCodec {
        return NetworkStatus_JsonCodec.instance
    }
    public static binCodec(): NetworkStatus_UEBACodec {
        return NetworkStatus_UEBACodec.instance
    }
}

export class NetworkStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: NetworkStatus): unknown {
        if (this !== NetworkStatus_JsonCodec.lazyInstance.value) {
          return NetworkStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "state": NetworkState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "url": value.url,
            "failure": value.failure === undefined ? null : NetworkFailure_JsonCodec.instance.encode(BaboonCodecContext.Default, value.failure),
            "detail": value.detail === undefined ? null : value.detail,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): NetworkStatus {
        if (this !== NetworkStatus_JsonCodec .lazyInstance.value) {
            return NetworkStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new NetworkStatus (
            NetworkState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]),
            obj["url"] as string,
            obj["failure"] === undefined || obj["failure"] === null ? undefined : obj["failure"] === undefined || obj["failure"] === null ? undefined : NetworkFailure_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["failure"]),
            obj["detail"] === undefined || obj["detail"] === null ? undefined : obj["detail"] === undefined || obj["detail"] === null ? undefined : obj["detail"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkStatus'
    public baboonTypeIdentifier() {
        return NetworkStatus_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkStatus_JsonCodec())
    public static get instance(): NetworkStatus_JsonCodec {
        return NetworkStatus_JsonCodec.lazyInstance.value
    }
}

export class NetworkStatus_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: NetworkStatus, writer: BaboonBinWriter): void {
        if (this !== NetworkStatus_UEBACodec.lazyInstance.value) {
            NetworkStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                NetworkState_UEBACodec.instance.encode(ctx, value.state, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.url);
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
                if (value.failure === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                NetworkFailure_UEBACodec.instance.encode(ctx, value.failure, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.detail === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.detail);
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
            NetworkState_UEBACodec.instance.encode(ctx, value.state, writer);
            BinTools.writeString(writer, value.url);
            if (value.failure === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                NetworkFailure_UEBACodec.instance.encode(ctx, value.failure, writer);
            }
            if (value.detail === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.detail);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): NetworkStatus {
        if (this !== NetworkStatus_UEBACodec .lazyInstance.value) {
            return NetworkStatus_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const state = NetworkState_UEBACodec.instance.decode(ctx, reader);
        const url = BinTools.readString(reader);
        const failure = (!BinTools.readBool(reader) ? undefined : NetworkFailure_UEBACodec.instance.decode(ctx, reader));
        const detail = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new NetworkStatus(
            state,
            url,
            failure,
            detail,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkStatus_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkStatus_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkStatus'
    public baboonTypeIdentifier() {
        return NetworkStatus_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkStatus_UEBACodec())
    public static get instance(): NetworkStatus_UEBACodec {
        return NetworkStatus_UEBACodec.lazyInstance.value
    }
}