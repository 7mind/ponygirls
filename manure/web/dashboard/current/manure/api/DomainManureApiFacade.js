import { AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, BaboonDomainVersion, Lazy } from '../../BaboonSharedRuntime.js';
import { BaboonCodecsFacade } from '../../BaboonCodecsFacade.js';
import { Artifact_JsonCodec, Artifact_UEBACodec } from './Artifact.js';
import { ArtifactKind_JsonCodec, ArtifactKind_UEBACodec } from './ArtifactKind.js';
import { ArtifactPatch_JsonCodec, ArtifactPatch_UEBACodec } from './ArtifactPatch.js';
import { ArtifactState_JsonCodec, ArtifactState_UEBACodec } from './ArtifactState.js';
import { ArtifactValues_JsonCodec, ArtifactValues_UEBACodec } from './ArtifactValues.js';
import { ByteRange_JsonCodec, ByteRange_UEBACodec } from './ByteRange.js';
import { Capabilities_JsonCodec, Capabilities_UEBACodec } from './Capabilities.js';
import { CataloguePage_JsonCodec, CataloguePage_UEBACodec } from './CataloguePage.js';
import { CatalogueQuery_JsonCodec, CatalogueQuery_UEBACodec } from './CatalogueQuery.js';
import { CatalogueSort_JsonCodec, CatalogueSort_UEBACodec } from './CatalogueSort.js';
import { ChunkReceipt_JsonCodec, ChunkReceipt_UEBACodec } from './ChunkReceipt.js';
import { ClientEnvelope_JsonCodec, ClientEnvelope_UEBACodec } from './ClientEnvelope.js';
import { Command_JsonCodec, Command_UEBACodec } from './Command.js';
import { ContentCommand_JsonCodec, ContentCommand_UEBACodec } from './ContentCommand.js';
import { ContentEnvelope_JsonCodec, ContentEnvelope_UEBACodec } from './ContentEnvelope.js';
import { ContentMode_JsonCodec, ContentMode_UEBACodec } from './ContentMode.js';
import { Edit_JsonCodec, Edit_UEBACodec } from './Edit.js';
import { EditPage_JsonCodec, EditPage_UEBACodec } from './EditPage.js';
import { ErrorCode_JsonCodec, ErrorCode_UEBACodec } from './ErrorCode.js';
import { EvidenceField_JsonCodec, EvidenceField_UEBACodec } from './EvidenceField.js';
import { ExpiryChange_JsonCodec, ExpiryChange_UEBACodec } from './ExpiryChange.js';
import { Failure_JsonCodec, Failure_UEBACodec } from './Failure.js';
import { FileProgress_JsonCodec, FileProgress_UEBACodec } from './FileProgress.js';
import { Manifest_JsonCodec, Manifest_UEBACodec } from './Manifest.js';
import { ManifestEntry_JsonCodec, ManifestEntry_UEBACodec } from './ManifestEntry.js';
import { Principal_JsonCodec, Principal_UEBACodec } from './Principal.js';
import { PrincipalType_JsonCodec, PrincipalType_UEBACodec } from './PrincipalType.js';
import { Result_JsonCodec, Result_UEBACodec } from './Result.js';
import { SearchCountScope_JsonCodec, SearchCountScope_UEBACodec } from './SearchCountScope.js';
import { SearchEvidence_JsonCodec, SearchEvidence_UEBACodec } from './SearchEvidence.js';
import { SearchFilter_JsonCodec, SearchFilter_UEBACodec } from './SearchFilter.js';
import { SearchHit_JsonCodec, SearchHit_UEBACodec } from './SearchHit.js';
import { SearchMode_JsonCodec, SearchMode_UEBACodec } from './SearchMode.js';
import { SearchPage_JsonCodec, SearchPage_UEBACodec } from './SearchPage.js';
import { SearchQuery_JsonCodec, SearchQuery_UEBACodec } from './SearchQuery.js';
import { ServerEnvelope_JsonCodec, ServerEnvelope_UEBACodec } from './ServerEnvelope.js';
import { SortDirection_JsonCodec, SortDirection_UEBACodec } from './SortDirection.js';
import { UploadStatus_JsonCodec, UploadStatus_UEBACodec } from './UploadStatus.js';
import { ValueChange_JsonCodec, ValueChange_UEBACodec } from './ValueChange.js';
import { ValueEntry_JsonCodec, ValueEntry_UEBACodec } from './ValueEntry.js';
import { VersionInfo_JsonCodec, VersionInfo_UEBACodec } from './VersionInfo.js';
import { Visibility_JsonCodec, Visibility_UEBACodec } from './Visibility.js';
class DomainManureApiV1_0_0JsonCodecs extends AbstractBaboonJsonCodecs {
    constructor() {
        super();
        this.register(Artifact_JsonCodec.BaboonTypeIdentifier, new Lazy(() => Artifact_JsonCodec.instance));
        this.register(ArtifactKind_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ArtifactKind_JsonCodec.instance));
        this.register(ArtifactPatch_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ArtifactPatch_JsonCodec.instance));
        this.register(ArtifactState_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ArtifactState_JsonCodec.instance));
        this.register(ArtifactValues_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ArtifactValues_JsonCodec.instance));
        this.register(ByteRange_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ByteRange_JsonCodec.instance));
        this.register(Capabilities_JsonCodec.BaboonTypeIdentifier, new Lazy(() => Capabilities_JsonCodec.instance));
        this.register(CataloguePage_JsonCodec.BaboonTypeIdentifier, new Lazy(() => CataloguePage_JsonCodec.instance));
        this.register(CatalogueQuery_JsonCodec.BaboonTypeIdentifier, new Lazy(() => CatalogueQuery_JsonCodec.instance));
        this.register(CatalogueSort_JsonCodec.BaboonTypeIdentifier, new Lazy(() => CatalogueSort_JsonCodec.instance));
        this.register(ChunkReceipt_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ChunkReceipt_JsonCodec.instance));
        this.register(ClientEnvelope_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ClientEnvelope_JsonCodec.instance));
        this.register(Command_JsonCodec.BaboonTypeIdentifier, new Lazy(() => Command_JsonCodec.instance));
        this.register(ContentCommand_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ContentCommand_JsonCodec.instance));
        this.register(ContentEnvelope_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ContentEnvelope_JsonCodec.instance));
        this.register(ContentMode_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ContentMode_JsonCodec.instance));
        this.register(Edit_JsonCodec.BaboonTypeIdentifier, new Lazy(() => Edit_JsonCodec.instance));
        this.register(EditPage_JsonCodec.BaboonTypeIdentifier, new Lazy(() => EditPage_JsonCodec.instance));
        this.register(ErrorCode_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ErrorCode_JsonCodec.instance));
        this.register(EvidenceField_JsonCodec.BaboonTypeIdentifier, new Lazy(() => EvidenceField_JsonCodec.instance));
        this.register(ExpiryChange_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ExpiryChange_JsonCodec.instance));
        this.register(Failure_JsonCodec.BaboonTypeIdentifier, new Lazy(() => Failure_JsonCodec.instance));
        this.register(FileProgress_JsonCodec.BaboonTypeIdentifier, new Lazy(() => FileProgress_JsonCodec.instance));
        this.register(Manifest_JsonCodec.BaboonTypeIdentifier, new Lazy(() => Manifest_JsonCodec.instance));
        this.register(ManifestEntry_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ManifestEntry_JsonCodec.instance));
        this.register(Principal_JsonCodec.BaboonTypeIdentifier, new Lazy(() => Principal_JsonCodec.instance));
        this.register(PrincipalType_JsonCodec.BaboonTypeIdentifier, new Lazy(() => PrincipalType_JsonCodec.instance));
        this.register(Result_JsonCodec.BaboonTypeIdentifier, new Lazy(() => Result_JsonCodec.instance));
        this.register(SearchCountScope_JsonCodec.BaboonTypeIdentifier, new Lazy(() => SearchCountScope_JsonCodec.instance));
        this.register(SearchEvidence_JsonCodec.BaboonTypeIdentifier, new Lazy(() => SearchEvidence_JsonCodec.instance));
        this.register(SearchFilter_JsonCodec.BaboonTypeIdentifier, new Lazy(() => SearchFilter_JsonCodec.instance));
        this.register(SearchHit_JsonCodec.BaboonTypeIdentifier, new Lazy(() => SearchHit_JsonCodec.instance));
        this.register(SearchMode_JsonCodec.BaboonTypeIdentifier, new Lazy(() => SearchMode_JsonCodec.instance));
        this.register(SearchPage_JsonCodec.BaboonTypeIdentifier, new Lazy(() => SearchPage_JsonCodec.instance));
        this.register(SearchQuery_JsonCodec.BaboonTypeIdentifier, new Lazy(() => SearchQuery_JsonCodec.instance));
        this.register(ServerEnvelope_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ServerEnvelope_JsonCodec.instance));
        this.register(SortDirection_JsonCodec.BaboonTypeIdentifier, new Lazy(() => SortDirection_JsonCodec.instance));
        this.register(UploadStatus_JsonCodec.BaboonTypeIdentifier, new Lazy(() => UploadStatus_JsonCodec.instance));
        this.register(ValueChange_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ValueChange_JsonCodec.instance));
        this.register(ValueEntry_JsonCodec.BaboonTypeIdentifier, new Lazy(() => ValueEntry_JsonCodec.instance));
        this.register(VersionInfo_JsonCodec.BaboonTypeIdentifier, new Lazy(() => VersionInfo_JsonCodec.instance));
        this.register(Visibility_JsonCodec.BaboonTypeIdentifier, new Lazy(() => Visibility_JsonCodec.instance));
    }
}
class DomainManureApiV1_0_0UebaCodecs extends AbstractBaboonUebaCodecs {
    constructor() {
        super();
        this.register(Artifact_UEBACodec.BaboonTypeIdentifier, new Lazy(() => Artifact_UEBACodec.instance));
        this.register(ArtifactKind_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ArtifactKind_UEBACodec.instance));
        this.register(ArtifactPatch_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ArtifactPatch_UEBACodec.instance));
        this.register(ArtifactState_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ArtifactState_UEBACodec.instance));
        this.register(ArtifactValues_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ArtifactValues_UEBACodec.instance));
        this.register(ByteRange_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ByteRange_UEBACodec.instance));
        this.register(Capabilities_UEBACodec.BaboonTypeIdentifier, new Lazy(() => Capabilities_UEBACodec.instance));
        this.register(CataloguePage_UEBACodec.BaboonTypeIdentifier, new Lazy(() => CataloguePage_UEBACodec.instance));
        this.register(CatalogueQuery_UEBACodec.BaboonTypeIdentifier, new Lazy(() => CatalogueQuery_UEBACodec.instance));
        this.register(CatalogueSort_UEBACodec.BaboonTypeIdentifier, new Lazy(() => CatalogueSort_UEBACodec.instance));
        this.register(ChunkReceipt_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ChunkReceipt_UEBACodec.instance));
        this.register(ClientEnvelope_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ClientEnvelope_UEBACodec.instance));
        this.register(Command_UEBACodec.BaboonTypeIdentifier, new Lazy(() => Command_UEBACodec.instance));
        this.register(ContentCommand_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ContentCommand_UEBACodec.instance));
        this.register(ContentEnvelope_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ContentEnvelope_UEBACodec.instance));
        this.register(ContentMode_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ContentMode_UEBACodec.instance));
        this.register(Edit_UEBACodec.BaboonTypeIdentifier, new Lazy(() => Edit_UEBACodec.instance));
        this.register(EditPage_UEBACodec.BaboonTypeIdentifier, new Lazy(() => EditPage_UEBACodec.instance));
        this.register(ErrorCode_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ErrorCode_UEBACodec.instance));
        this.register(EvidenceField_UEBACodec.BaboonTypeIdentifier, new Lazy(() => EvidenceField_UEBACodec.instance));
        this.register(ExpiryChange_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ExpiryChange_UEBACodec.instance));
        this.register(Failure_UEBACodec.BaboonTypeIdentifier, new Lazy(() => Failure_UEBACodec.instance));
        this.register(FileProgress_UEBACodec.BaboonTypeIdentifier, new Lazy(() => FileProgress_UEBACodec.instance));
        this.register(Manifest_UEBACodec.BaboonTypeIdentifier, new Lazy(() => Manifest_UEBACodec.instance));
        this.register(ManifestEntry_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ManifestEntry_UEBACodec.instance));
        this.register(Principal_UEBACodec.BaboonTypeIdentifier, new Lazy(() => Principal_UEBACodec.instance));
        this.register(PrincipalType_UEBACodec.BaboonTypeIdentifier, new Lazy(() => PrincipalType_UEBACodec.instance));
        this.register(Result_UEBACodec.BaboonTypeIdentifier, new Lazy(() => Result_UEBACodec.instance));
        this.register(SearchCountScope_UEBACodec.BaboonTypeIdentifier, new Lazy(() => SearchCountScope_UEBACodec.instance));
        this.register(SearchEvidence_UEBACodec.BaboonTypeIdentifier, new Lazy(() => SearchEvidence_UEBACodec.instance));
        this.register(SearchFilter_UEBACodec.BaboonTypeIdentifier, new Lazy(() => SearchFilter_UEBACodec.instance));
        this.register(SearchHit_UEBACodec.BaboonTypeIdentifier, new Lazy(() => SearchHit_UEBACodec.instance));
        this.register(SearchMode_UEBACodec.BaboonTypeIdentifier, new Lazy(() => SearchMode_UEBACodec.instance));
        this.register(SearchPage_UEBACodec.BaboonTypeIdentifier, new Lazy(() => SearchPage_UEBACodec.instance));
        this.register(SearchQuery_UEBACodec.BaboonTypeIdentifier, new Lazy(() => SearchQuery_UEBACodec.instance));
        this.register(ServerEnvelope_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ServerEnvelope_UEBACodec.instance));
        this.register(SortDirection_UEBACodec.BaboonTypeIdentifier, new Lazy(() => SortDirection_UEBACodec.instance));
        this.register(UploadStatus_UEBACodec.BaboonTypeIdentifier, new Lazy(() => UploadStatus_UEBACodec.instance));
        this.register(ValueChange_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ValueChange_UEBACodec.instance));
        this.register(ValueEntry_UEBACodec.BaboonTypeIdentifier, new Lazy(() => ValueEntry_UEBACodec.instance));
        this.register(VersionInfo_UEBACodec.BaboonTypeIdentifier, new Lazy(() => VersionInfo_UEBACodec.instance));
        this.register(Visibility_UEBACodec.BaboonTypeIdentifier, new Lazy(() => Visibility_UEBACodec.instance));
    }
}
class DomainManureApiV1_0_0Conversions {
    versionsFrom() { return []; }
    versionTo() { return '1.0.0'; }
}
class DomainManureApiV1_0_0Meta {
    static SAME_IN = {
        "manure.api/:#Artifact": ['1.0.0'],
        "manure.api/:#ArtifactKind": ['1.0.0'],
        "manure.api/:#ArtifactPatch": ['1.0.0'],
        "manure.api/:#ArtifactState": ['1.0.0'],
        "manure.api/:#ArtifactValues": ['1.0.0'],
        "manure.api/:#ByteRange": ['1.0.0'],
        "manure.api/:#Capabilities": ['1.0.0'],
        "manure.api/:#CataloguePage": ['1.0.0'],
        "manure.api/:#CatalogueQuery": ['1.0.0'],
        "manure.api/:#CatalogueSort": ['1.0.0'],
        "manure.api/:#ChunkReceipt": ['1.0.0'],
        "manure.api/:#ClientEnvelope": ['1.0.0'],
        "manure.api/:#Command": ['1.0.0'],
        "manure.api/:#ContentCommand": ['1.0.0'],
        "manure.api/:#ContentEnvelope": ['1.0.0'],
        "manure.api/:#ContentMode": ['1.0.0'],
        "manure.api/:#Edit": ['1.0.0'],
        "manure.api/:#EditPage": ['1.0.0'],
        "manure.api/:#ErrorCode": ['1.0.0'],
        "manure.api/:#EvidenceField": ['1.0.0'],
        "manure.api/:#ExpiryChange": ['1.0.0'],
        "manure.api/:#Failure": ['1.0.0'],
        "manure.api/:#FileProgress": ['1.0.0'],
        "manure.api/:#Manifest": ['1.0.0'],
        "manure.api/:#ManifestEntry": ['1.0.0'],
        "manure.api/:#Principal": ['1.0.0'],
        "manure.api/:#PrincipalType": ['1.0.0'],
        "manure.api/:#Result": ['1.0.0'],
        "manure.api/:#SearchCountScope": ['1.0.0'],
        "manure.api/:#SearchEvidence": ['1.0.0'],
        "manure.api/:#SearchFilter": ['1.0.0'],
        "manure.api/:#SearchHit": ['1.0.0'],
        "manure.api/:#SearchMode": ['1.0.0'],
        "manure.api/:#SearchPage": ['1.0.0'],
        "manure.api/:#SearchQuery": ['1.0.0'],
        "manure.api/:#ServerEnvelope": ['1.0.0'],
        "manure.api/:#SortDirection": ['1.0.0'],
        "manure.api/:#UploadStatus": ['1.0.0'],
        "manure.api/:#ValueChange": ['1.0.0'],
        "manure.api/:#ValueEntry": ['1.0.0'],
        "manure.api/:#VersionInfo": ['1.0.0'],
        "manure.api/:#Visibility": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#CreateGrant": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#DeleteArtifact": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#FinishUpload": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#GetArtifact": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#GetCapabilities": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#GetExternalPassword": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#GetManifest": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#GetUploadStatus": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#GetValues": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#InitUpload": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#ListArtifacts": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#ListEdits": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#Login": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#Logout": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#PatchArtifact": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#PutValues": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#RotateExternalPassword": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#Search": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#SetEditable": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#Version": ['1.0.0'],
        "manure.api/[manure.api/:#Command]#Whoami": ['1.0.0'],
        "manure.api/[manure.api/:#ContentCommand]#GetManifest": ['1.0.0'],
        "manure.api/[manure.api/:#ContentCommand]#GetValues": ['1.0.0'],
        "manure.api/[manure.api/:#ContentCommand]#Logout": ['1.0.0'],
        "manure.api/[manure.api/:#ContentCommand]#PutValues": ['1.0.0'],
        "manure.api/[manure.api/:#ContentCommand]#RedeemGrant": ['1.0.0'],
        "manure.api/[manure.api/:#ContentCommand]#Unlock": ['1.0.0'],
        "manure.api/[manure.api/:#ExpiryChange]#Clear": ['1.0.0'],
        "manure.api/[manure.api/:#ExpiryChange]#Keep": ['1.0.0'],
        "manure.api/[manure.api/:#ExpiryChange]#Set": ['1.0.0'],
        "manure.api/[manure.api/:#ManifestEntry]#Directory": ['1.0.0'],
        "manure.api/[manure.api/:#ManifestEntry]#File": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#ArtifactInfo": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#ArtifactManifest": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#ArtifactPatched": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#CapabilityInfo": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#Catalogue": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#EditHistory": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#Error": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#ExternalPasswordRetrieved": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#GrantCreated": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#Identity": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#Ok": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#PasswordRotated": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#SearchResults": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#UploadFinished": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#UploadInitialized": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#UploadProgress": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#ValuesInfo": ['1.0.0'],
        "manure.api/[manure.api/:#Result]#Version": ['1.0.0'],
    };
    static FORWARD = {
        "manure.api/:#Artifact": { '1.0.0': 'identical' },
        "manure.api/:#ArtifactKind": { '1.0.0': 'identical' },
        "manure.api/:#ArtifactPatch": { '1.0.0': 'identical' },
        "manure.api/:#ArtifactState": { '1.0.0': 'identical' },
        "manure.api/:#ArtifactValues": { '1.0.0': 'identical' },
        "manure.api/:#ByteRange": { '1.0.0': 'identical' },
        "manure.api/:#Capabilities": { '1.0.0': 'identical' },
        "manure.api/:#CataloguePage": { '1.0.0': 'identical' },
        "manure.api/:#CatalogueQuery": { '1.0.0': 'identical' },
        "manure.api/:#CatalogueSort": { '1.0.0': 'identical' },
        "manure.api/:#ChunkReceipt": { '1.0.0': 'identical' },
        "manure.api/:#ClientEnvelope": { '1.0.0': 'identical' },
        "manure.api/:#Command": { '1.0.0': 'identical' },
        "manure.api/:#ContentCommand": { '1.0.0': 'identical' },
        "manure.api/:#ContentEnvelope": { '1.0.0': 'identical' },
        "manure.api/:#ContentMode": { '1.0.0': 'identical' },
        "manure.api/:#Edit": { '1.0.0': 'identical' },
        "manure.api/:#EditPage": { '1.0.0': 'identical' },
        "manure.api/:#ErrorCode": { '1.0.0': 'identical' },
        "manure.api/:#EvidenceField": { '1.0.0': 'identical' },
        "manure.api/:#ExpiryChange": { '1.0.0': 'identical' },
        "manure.api/:#Failure": { '1.0.0': 'identical' },
        "manure.api/:#FileProgress": { '1.0.0': 'identical' },
        "manure.api/:#Manifest": { '1.0.0': 'identical' },
        "manure.api/:#ManifestEntry": { '1.0.0': 'identical' },
        "manure.api/:#Principal": { '1.0.0': 'identical' },
        "manure.api/:#PrincipalType": { '1.0.0': 'identical' },
        "manure.api/:#Result": { '1.0.0': 'identical' },
        "manure.api/:#SearchCountScope": { '1.0.0': 'identical' },
        "manure.api/:#SearchEvidence": { '1.0.0': 'identical' },
        "manure.api/:#SearchFilter": { '1.0.0': 'identical' },
        "manure.api/:#SearchHit": { '1.0.0': 'identical' },
        "manure.api/:#SearchMode": { '1.0.0': 'identical' },
        "manure.api/:#SearchPage": { '1.0.0': 'identical' },
        "manure.api/:#SearchQuery": { '1.0.0': 'identical' },
        "manure.api/:#ServerEnvelope": { '1.0.0': 'identical' },
        "manure.api/:#SortDirection": { '1.0.0': 'identical' },
        "manure.api/:#UploadStatus": { '1.0.0': 'identical' },
        "manure.api/:#ValueChange": { '1.0.0': 'identical' },
        "manure.api/:#ValueEntry": { '1.0.0': 'identical' },
        "manure.api/:#VersionInfo": { '1.0.0': 'identical' },
        "manure.api/:#Visibility": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#CreateGrant": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#DeleteArtifact": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#FinishUpload": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#GetArtifact": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#GetCapabilities": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#GetExternalPassword": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#GetManifest": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#GetUploadStatus": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#GetValues": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#InitUpload": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#ListArtifacts": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#ListEdits": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#Login": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#Logout": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#PatchArtifact": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#PutValues": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#RotateExternalPassword": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#Search": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#SetEditable": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#Version": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Command]#Whoami": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ContentCommand]#GetManifest": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ContentCommand]#GetValues": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ContentCommand]#Logout": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ContentCommand]#PutValues": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ContentCommand]#RedeemGrant": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ContentCommand]#Unlock": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ExpiryChange]#Clear": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ExpiryChange]#Keep": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ExpiryChange]#Set": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ManifestEntry]#Directory": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#ManifestEntry]#File": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#ArtifactInfo": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#ArtifactManifest": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#ArtifactPatched": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#CapabilityInfo": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#Catalogue": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#EditHistory": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#Error": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#ExternalPasswordRetrieved": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#GrantCreated": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#Identity": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#Ok": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#PasswordRotated": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#SearchResults": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#UploadFinished": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#UploadInitialized": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#UploadProgress": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#ValuesInfo": { '1.0.0': 'identical' },
        "manure.api/[manure.api/:#Result]#Version": { '1.0.0': 'identical' },
    };
    sameInVersions(typeId) { return [...(DomainManureApiV1_0_0Meta.SAME_IN[typeId] ?? [])]; }
    forwardReadableVersions(typeId) { return DomainManureApiV1_0_0Meta.FORWARD[typeId] ?? {}; }
}
export class DomainManureApiFacade extends BaboonCodecsFacade {
    constructor() {
        super();
        this.register(new BaboonDomainVersion('manure.api', '1.0.0'), () => new DomainManureApiV1_0_0JsonCodecs(), () => new DomainManureApiV1_0_0UebaCodecs(), () => new DomainManureApiV1_0_0Conversions(), () => new DomainManureApiV1_0_0Meta());
    }
}
